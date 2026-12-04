package com.github.dsquare68.homeforge.plugin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import tools.jackson.databind.json.JsonMapper;

/**
 * The online plugin store: reads its index and turns an entry into a verified
 * jar in the plugins directory, ready for
 * {@link PluginManagerService#installPlugin(Path)}.
 */
@Service
public class PluginMetaService {

    private static final Logger log = LoggerFactory.getLogger(PluginMetaService.class);

    private static final Pattern SAFE_ID = Pattern.compile("^[a-zA-Z0-9_-]+$");
    private static final Pattern SAFE_VERSION = Pattern.compile("^[a-zA-Z0-9._-]+$");
    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-fA-F]{64}$");

    private record StoreIndex(List<StorePlugin> plugins) {
    }

    private final PluginMetaClient client;
    private final JsonMapper jsonMapper;
    private final PluginManagerService pluginManagerService;

    @Value("${hub.plugins.dir}")
    private String pluginsDir;

    /** {@code local} or {@code store}, see application.properties. */
    @Value("${hub.plugins.source:local}")
    private String source;

    public PluginMetaService(PluginMetaClient client, JsonMapper jsonMapper,
            PluginManagerService pluginManagerService) {
        this.client = client;
        this.jsonMapper = jsonMapper;
        this.pluginManagerService = pluginManagerService;
    }

    @PostConstruct
    void checkSource() {
        String value = source.trim().toLowerCase(Locale.ROOT);
        if (!value.equals("local") && !value.equals("store")) {
            throw new IllegalStateException("hub.plugins.source must be 'local' or 'store', was '" + source + "'");
        }
        source = value;
        log.info("Plugin source: {}", source);
    }

    /** Whether plugins may be installed from the online store ({@code hub.plugins.source=store}). */
    public boolean isStoreMode() {
        return "store".equals(source);
    }

    /**
     * Downloads, verifies and installs the store plugin with this id, then
     * starts it - no restart needed.
     *
     * @return the installed plugin's id
     */
    public String installFromStore(String pluginId) {
        if (!isStoreMode()) {
            throw new IllegalStateException("Store installs are off (hub.plugins.source=local)");
        }
        StorePlugin plugin = find(pluginId)
                .orElseThrow(() -> new IllegalArgumentException("Plugin '" + pluginId + "' is not in the store"));
        if (pluginManagerService.isInstalled(pluginId)) {
            throw new IllegalStateException("Plugin '" + pluginId + "' is already installed");
        }
        return pluginManagerService.installPlugin(download(plugin));
    }

    public boolean isStoreConfigured() {
        return client.isConfigured();
    }

    /** Every valid entry of the store index, sorted by name. Invalid entries are logged and skipped. */
    public List<StorePlugin> availablePlugins() {
        StoreIndex index = jsonMapper.readValue(client.fetchIndex(), StoreIndex.class);
        if (index == null || index.plugins() == null) {
            return List.of();
        }
        return index.plugins().stream()
                .filter(this::isValid)
                .sorted((a, b) -> displayName(a).compareToIgnoreCase(displayName(b)))
                .toList();
    }

    public Optional<StorePlugin> find(String pluginId) {
        return availablePlugins().stream().filter(p -> p.id().equals(pluginId)).findFirst();
    }

    /**
     * Downloads {@code plugin}'s jar, checks its SHA-256 and its manifest
     * {@code Plugin-Id}, and only then moves it into the plugins directory as
     * {@code <id>-<version>.jar}. Nothing is left behind on failure.
     *
     * @return the jar's final path
     */
    public Path download(StorePlugin plugin) {
        Path dir = Path.of(pluginsDir);
        Path target = dir.resolve(plugin.id() + "-" + plugin.version() + ".jar");
        if (Files.exists(target)) {
            throw new IllegalStateException("Plugin file already exists: " + target.getFileName());
        }

        Path partial = null;
        try {
            // ".part", not ".jar": a half-written file must never look like a plugin.
            partial = Files.createTempFile(dir, plugin.id() + "-", ".part");
            client.download(plugin.jar(), partial);

            String actual = sha256(partial);
            if (!actual.equalsIgnoreCase(plugin.sha256())) {
                throw new IllegalStateException("Checksum mismatch for '" + plugin.id()
                        + "': expected " + plugin.sha256() + ", got " + actual);
            }

            String manifestId = manifestPluginId(partial);
            if (!plugin.id().equals(manifestId)) {
                throw new IllegalStateException("Jar for '" + plugin.id()
                        + "' declares Plugin-Id '" + manifestId + "'");
            }

            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE);
            partial = null;
            log.info("Downloaded plugin '{}' {} to {}", plugin.id(), plugin.version(), target);
            return target;
        } catch (IOException e) {
            throw new IllegalStateException("Could not download plugin '" + plugin.id() + "': " + e.getMessage(), e);
        } finally {
            deleteQuietly(partial);
        }
    }

    private boolean isValid(StorePlugin plugin) {
        String problem = null;
        if (plugin.id() == null || !SAFE_ID.matcher(plugin.id()).matches()) {
            problem = "invalid id";
        } else if (plugin.version() == null || !SAFE_VERSION.matcher(plugin.version()).matches()) {
            problem = "invalid version";
        } else if (plugin.jar() == null || plugin.jar().isBlank()) {
            problem = "missing jar";
        } else if (plugin.sha256() == null || !SHA256_HEX.matcher(plugin.sha256()).matches()) {
            problem = "missing or invalid sha256";
        }
        if (problem != null) {
            log.warn("Skipping plugin store entry {}: {}", plugin.id(), problem);
            return false;
        }
        return true;
    }

    private static String displayName(StorePlugin plugin) {
        return plugin.name() != null ? plugin.name() : plugin.id();
    }

    private static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) > 0;) {
                digest.update(buffer, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String manifestPluginId(Path jarPath) throws IOException {
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            Manifest manifest = jar.getManifest();
            String id = manifest == null ? null : manifest.getMainAttributes().getValue("Plugin-Id");
            return id == null ? null : id.trim();
        }
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Could not delete {}: {}", file, e.getMessage());
        }
    }
}

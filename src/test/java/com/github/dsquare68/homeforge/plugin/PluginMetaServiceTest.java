package com.github.dsquare68.homeforge.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.json.JsonMapper;

class PluginMetaServiceTest {

    @TempDir
    Path pluginsDir;

    private HttpServer server;
    private final Map<String, byte[]> files = new ConcurrentHashMap<>();
    private PluginMetaService service;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = files.get(exchange.getRequestURI().getPath());
            boolean authorized = "Basic aHViY2xpZW50OnNlY3JldA==".equals(
                    exchange.getRequestHeaders().getFirst("Authorization"));
            int status = !authorized ? 401 : body == null ? 404 : 200;
            exchange.sendResponseHeaders(status, body == null || !authorized ? -1 : body.length);
            if (status == 200) {
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();

        PluginMetaClient client = new PluginMetaClient();
        ReflectionTestUtils.setField(client, "storeUrl", "http://127.0.0.1:" + server.getAddress().getPort());
        ReflectionTestUtils.setField(client, "user", "hubclient");
        ReflectionTestUtils.setField(client, "password", "secret");
        ReflectionTestUtils.setField(client, "indexPath", "/metadata/plugins.json");
        client.init();

        service = new PluginMetaService(client, JsonMapper.builder().build(), mock(PluginManagerService.class));
        ReflectionTestUtils.setField(service, "pluginsDir", pluginsDir.toString());
        ReflectionTestUtils.setField(service, "source", "store");
        service.checkSource();
    }

    @Test
    void localSourceRefusesStoreInstalls() {
        ReflectionTestUtils.setField(service, "source", "LOCAL");
        service.checkSource();

        assertThat(service.isStoreMode()).isFalse();
        assertThatThrownBy(() -> service.installFromStore("gym"))
                .hasMessageContaining("hub.plugins.source=local");
    }

    @Test
    void rejectsUnknownSource() {
        ReflectionTestUtils.setField(service, "source", "both");

        assertThatThrownBy(service::checkSource).hasMessageContaining("'local' or 'store'");
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void listsValidEntriesAndSkipsInvalidOnes() {
        index("""
                {"plugins": [
                  {"id": "gym", "name": "Gym Tracker", "version": "1.0.0", "jar": "/p/gym.jar", "sha256": "%s"},
                  {"id": "../evil", "name": "Evil", "version": "1", "jar": "/p/e.jar", "sha256": "%s"},
                  {"id": "nohash", "name": "No Hash", "version": "1", "jar": "/p/n.jar"}
                ]}""".formatted("a".repeat(64), "a".repeat(64)));

        assertThat(service.availablePlugins()).extracting(StorePlugin::id).containsExactly("gym");
    }

    @Test
    void downloadsVerifiedJarIntoPluginsDir() throws Exception {
        byte[] jar = pluginJar("gym");
        files.put("/p/gym.jar", jar);

        Path installed = service.download(new StorePlugin("gym", "Gym", "1.0.0", null, "/p/gym.jar", sha256(jar)));

        assertThat(installed).isEqualTo(pluginsDir.resolve("gym-1.0.0.jar"));
        assertThat(Files.readAllBytes(installed)).isEqualTo(jar);
        assertThat(Files.list(pluginsDir)).hasSize(1);
    }

    @Test
    void rejectsChecksumMismatchAndLeavesNothingBehind() throws Exception {
        files.put("/p/gym.jar", pluginJar("gym"));

        assertThatThrownBy(() -> service.download(
                new StorePlugin("gym", "Gym", "1.0.0", null, "/p/gym.jar", "0".repeat(64))))
                .hasMessageContaining("Checksum mismatch");
        assertThat(Files.list(pluginsDir)).isEmpty();
    }

    @Test
    void rejectsJarDeclaringAnotherPluginId() throws Exception {
        byte[] jar = pluginJar("football");
        files.put("/p/gym.jar", jar);

        assertThatThrownBy(() -> service.download(
                new StorePlugin("gym", "Gym", "1.0.0", null, "/p/gym.jar", sha256(jar))))
                .hasMessageContaining("declares Plugin-Id 'football'");
        assertThat(Files.list(pluginsDir)).isEmpty();
    }

    @Test
    void refusesJarUrlOnAnotherHost() {
        assertThatThrownBy(() -> service.download(
                new StorePlugin("gym", "Gym", "1.0.0", null, "https://example.org/gym.jar", "0".repeat(64))))
                .hasMessageContaining("Refusing plugin store URL");
        assertThat(pluginsDir).isEmptyDirectory();
    }

    private void index(String json) {
        files.put("/metadata/plugins.json", json.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] pluginJar(String pluginId) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Plugin-Id", pluginId);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JarOutputStream out = new JarOutputStream(bytes, manifest)) {
            // manifest only
        }
        return bytes.toByteArray();
    }

    private static String sha256(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }
}

package com.github.dsquare68.homeforge.plugin;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.util.Objects;

import javax.net.ssl.SSLContext;

import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.core5.ssl.SSLContextBuilder;
import org.apache.hc.core5.ssl.TrustStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

/**
 * HTTP access to the online plugin store: the {@code plugins.json} index and
 * the plugin jars it points at. One pooled client for the life of HUB.
 *
 * <p>Every request carries the store's Basic-auth credentials, so jar URLs
 * that point anywhere other than {@code hub.plugin-store.url}'s own origin are
 * refused rather than followed.
 */
@Component
public class PluginMetaClient {

    private static final Logger log = LoggerFactory.getLogger(PluginMetaClient.class);

    @Value("${hub.plugin-store.url}")
    private String storeUrl;

    @Value("${hub.plugin-store.user}")
    private String user;

    @Value("${hub.plugin-store.password}")
    private String password;

    @Value("${hub.plugin-store.index}")
    private String indexPath;

    /**
     * Accept the store's self-signed certificate. Only meant for a private
     * store reached by IP; leave {@code false} for anything with a real
     * certificate, so the JVM's normal trust and hostname checks apply.
     */
    @Value("${hub.plugin-store.trust-self-signed:false}")
    private boolean trustSelfSigned;

    private CloseableHttpClient httpClient;
    private RestTemplate restTemplate;

    @PostConstruct
    void init() throws GeneralSecurityException {
        var connections = PoolingHttpClientConnectionManagerBuilder.create();
        if (trustSelfSigned) {
            log.warn("Plugin store TLS: trusting self-signed certificates (hub.plugin-store.trust-self-signed=true)");
            TrustStrategy selfSignedOnly = (chain, authType) -> chain.length == 1;
            SSLContext sslContext = SSLContextBuilder.create()
                    .loadTrustMaterial(selfSignedOnly)
                    .build();
            connections.setTlsSocketStrategy(new DefaultClientTlsStrategy(sslContext, NoopHostnameVerifier.INSTANCE));
        }
        httpClient = HttpClients.custom()
                .setConnectionManager(connections.build())
                .build();
        restTemplate = new RestTemplate(new HttpComponentsClientHttpRequestFactory(httpClient));
    }

    @PreDestroy
    void close() throws IOException {
        if (httpClient != null) {
            httpClient.close();
        }
    }

    /** Whether a store URL is configured at all. */
    public boolean isConfigured() {
        return storeUrl != null && !storeUrl.isBlank();
    }

    /** The raw {@code plugins.json} body. */
    public String fetchIndex() {
        return restTemplate.execute(resolve(indexPath), HttpMethod.GET,
                request -> request.getHeaders().setBasicAuth(user, password),
                response -> new String(response.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * Streams the jar at {@code jarPath} (relative to the store, or an absolute
     * URL on the store's own origin) into {@code target}, replacing it.
     */
    public void download(String jarPath, Path target) {
        restTemplate.execute(resolve(jarPath), HttpMethod.GET,
                request -> {
                    request.getHeaders().setBasicAuth(user, password);
                    request.getHeaders().set(HttpHeaders.ACCEPT, "application/java-archive, application/octet-stream");
                },
                response -> {
                    try (InputStream in = response.getBody()) {
                        Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                    return null;
                });
    }

    private URI resolve(String path) {
        if (!isConfigured()) {
            throw new IllegalStateException("No plugin store configured (hub.plugin-store.url is empty)");
        }
        URI base = URI.create(storeUrl.endsWith("/") ? storeUrl : storeUrl + "/");
        URI resolved = base.resolve(path.startsWith("/") ? path.substring(1) : path);

        boolean sameOrigin = Objects.equals(base.getScheme(), resolved.getScheme())
                && Objects.equals(base.getHost(), resolved.getHost())
                && base.getPort() == resolved.getPort();
        if (!sameOrigin) {
            throw new IllegalArgumentException("Refusing plugin store URL outside " + storeUrl + ": " + resolved);
        }
        return resolved;
    }
}

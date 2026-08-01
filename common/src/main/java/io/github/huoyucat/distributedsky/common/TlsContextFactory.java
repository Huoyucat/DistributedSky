package io.github.huoyucat.distributedsky.common;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

public final class TlsContextFactory {
    private TlsContextFactory() {
    }

    public static SSLContext create(
            Path keyStorePath,
            String keyStorePasswordEnvironment,
            Path trustStorePath,
            String trustStorePasswordEnvironment
    ) throws IOException, ProtocolException {
        char[] keyPassword = requirePassword(keyStorePasswordEnvironment);
        char[] trustPassword = requirePassword(trustStorePasswordEnvironment);
        try {
            KeyStore keyStore = load(keyStorePath, keyPassword);
            KeyStore trustStore = load(trustStorePath, trustPassword);
            KeyManagerFactory keys = KeyManagerFactory.getInstance(
                    KeyManagerFactory.getDefaultAlgorithm());
            keys.init(keyStore, keyPassword);
            TrustManagerFactory trust = TrustManagerFactory.getInstance(
                    TrustManagerFactory.getDefaultAlgorithm());
            trust.init(trustStore);
            SSLContext context = SSLContext.getInstance("TLSv1.3");
            context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
            return context;
        } catch (GeneralSecurityException exception) {
            throw new ProtocolException("Could not initialize TLS context", exception);
        } finally {
            java.util.Arrays.fill(keyPassword, '\0');
            java.util.Arrays.fill(trustPassword, '\0');
        }
    }

    private static KeyStore load(Path path, char[] password)
            throws IOException, GeneralSecurityException {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(path)) {
            store.load(input, password);
        }
        return store;
    }

    private static char[] requirePassword(String environment) throws ProtocolException {
        if (environment == null || environment.isBlank()) {
            throw new ProtocolException("TLS password environment variable name is blank");
        }
        String value = System.getenv(environment);
        if (value == null || value.isEmpty()) {
            throw new ProtocolException(
                    "Required TLS password environment variable is not set: " + environment);
        }
        return value.toCharArray();
    }
}

package game.discovery;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Saves typing the long -Djavax.net.ssl... options during a demo: if they were not given,
 * use the classroom certificate made by setup-security.ps1 (config/grid-conquest.p12, password
 * "changeit", as documented in the README). Options given on the command line always win.
 */
public final class ClassroomTls {
    private static final Path STORE = Path.of("config", "grid-conquest.p12");
    private static final String PASSWORD = "changeit";

    private ClassroomTls() {
    }

    /** Server side (the lobby needs its key). Returns false if no keystore can be found. */
    public static boolean useDefaultKeyStore() {
        return useDefault("javax.net.ssl.keyStore", "javax.net.ssl.keyStorePassword");
    }

    /** Client side (to trust the lobby's certificate). Returns false if no trust store can be found. */
    public static boolean useDefaultTrustStore() {
        return useDefault("javax.net.ssl.trustStore", "javax.net.ssl.trustStorePassword");
    }

    private static boolean useDefault(String storeProperty, String passwordProperty) {
        if (System.getProperty(storeProperty) != null) return true;
        if (!Files.isRegularFile(STORE)) return false;
        System.setProperty(storeProperty, STORE.toString());
        if (System.getProperty(passwordProperty) == null) System.setProperty(passwordProperty, PASSWORD);
        return true;
    }

    public static String missingMessage() {
        return "TLS certificate " + STORE + " not found. Run setup-security.ps1 first "
                + "(or pass -Djavax.net.ssl.keyStore / trustStore).";
    }
}

package com.sparrowwallet.sparrow;

import java.nio.file.Path;

/**
 * Points Sparrow's home folder at a test class's own directory, and restores the previous home afterwards. Restoring rather than clearing keeps
 * the test classes that run afterwards in the same JVM on the temporary home set by TestHomeListener, rather than the user's real Sparrow home.
 */
public record TestHome(String previousHome) {
    public static TestHome use(Path home) {
        return new TestHome(System.setProperty(SparrowWallet.APP_HOME_PROPERTY, home.toString()));
    }

    public void restore() {
        if(previousHome == null) {
            System.clearProperty(SparrowWallet.APP_HOME_PROPERTY);
        } else {
            System.setProperty(SparrowWallet.APP_HOME_PROPERTY, previousHome);
        }
    }
}

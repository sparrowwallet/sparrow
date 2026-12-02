package com.sparrowwallet.sparrow;

import org.junit.platform.launcher.LauncherSession;
import org.junit.platform.launcher.LauncherSessionListener;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * Points Sparrow's home folder at a temporary one for each test JVM before any test runs, so that no test reads or writes the user's real
 * Sparrow home, such as by flushing its config or logging to its sparrow.log. Registered in META-INF/services, so it applies however the tests are run.
 */
public class TestHomeListener implements LauncherSessionListener {
    @Override
    public void launcherSessionOpened(LauncherSession session) {
        try {
            Path home = Files.createTempDirectory("sparrow-test-home");
            Runtime.getRuntime().addShutdownHook(new Thread(() -> delete(home)));
            System.setProperty(SparrowWallet.APP_HOME_PROPERTY, home.toString());
        } catch(IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void delete(Path home) {
        try(Stream<Path> paths = Files.walk(home)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        } catch(IOException e) {
            //left in the temporary directory
        }
    }
}

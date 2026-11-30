package com.analysis.tool.web;

import java.awt.Desktop;
import java.net.URI;

/**
 * Entry point for the local dashboard (the primary demonstration interface).
 *
 * <p>Starts the loopback-only web server and prints the URL to open in a
 * browser. The command line interface remains available as a fallback, so the
 * dashboard is additive: it reuses the same engine and never replaces it.
 *
 * <p>Usage:
 * <pre>
 *   java -jar target/CODE-CHANGE-ANALYSIS-1.0-SNAPSHOT.jar --web [--port=8080] [--no-open]
 * </pre>
 */
public final class WebMain {

    /** Default dashboard port. */
    public static final int DEFAULT_PORT = 8080;

    private WebMain() {
    }

    public static void main(String[] args) {
        int port = DEFAULT_PORT;
        boolean open = true;
        for (String arg : args) {
            if (arg.startsWith("--port=")) {
                String value = arg.substring("--port=".length()).trim();
                try {
                    port = Integer.parseInt(value);
                    if (port < 0 || port > 65535) {
                        throw new NumberFormatException(value);
                    }
                } catch (NumberFormatException e) {
                    System.err.println("Error: --port must be a number between 0 and 65535.");
                    System.exit(1);
                }
            } else if ("--no-open".equals(arg)) {
                open = false;
            }
        }

        WebServer server;
        try {
            server = WebServer.start(port);
        } catch (Exception e) {
            System.err.println("Error: could not start the local dashboard server on port " + port
                    + ": " + e.getMessage());
            System.err.println("Try another port, e.g. --port=8081");
            System.exit(1);
            return;
        }

        String url = server.getDashboardUrl();
        System.out.println("Change-Sensitive Regression Testing - local dashboard");
        System.out.println("Bound to the loopback interface only (not reachable from other machines).");
        System.out.println();
        System.out.println("  Open in your browser: " + url);
        System.out.println();
        System.out.println("Press Ctrl+C to stop the server.");

        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        if (open) {
            tryOpenBrowser(url);
        }

        // Keep the process alive until the user stops it (Ctrl+C). The HTTP
        // server's dispatcher thread does not guarantee a non-daemon thread on
        // every JDK, so returning from main() could otherwise shut the loopback
        // server down immediately after it prints its banner.
        try {
            Thread.currentThread().join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void tryOpenBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported()
                    && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(new URI(url));
            }
        } catch (Exception e) {
            // Opening the browser is a convenience; the printed URL is authoritative.
        }
    }
}

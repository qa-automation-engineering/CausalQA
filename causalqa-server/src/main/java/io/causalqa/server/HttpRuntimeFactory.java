package io.causalqa.server;

import java.io.IOException;

/** Dependency boundary for the packaged embedded web server. */
public interface HttpRuntimeFactory {
    HttpRuntime open(int port,boolean containerMode) throws IOException;
}

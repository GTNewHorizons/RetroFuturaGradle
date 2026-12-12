package com.gtnewhorizons.retrofuturagradle.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;

/**
 * Reads resources without the JDK's jar cache. The cached jars are shared by all class loaders, so closing one loader
 * would break the reads of another one using the same jars, such as a reobf task running in parallel.
 */
final class UncachedClassLoader extends URLClassLoader {

    UncachedClassLoader(URL[] urls) {
        super(urls);
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        final URL url = getResource(name);
        if (url == null) {
            return null;
        }
        try {
            final URLConnection connection = url.openConnection();
            connection.setUseCaches(false);
            return connection.getInputStream();
        } catch (IOException e) {
            return null;
        }
    }
}

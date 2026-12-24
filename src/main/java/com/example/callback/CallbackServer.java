package com.example.callback;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Receives an OAuth 2.0 redirect and displays its parameters (code, state, error...). */
public final class CallbackServer {

    private static final int PORT = 54545;
    private static final String PATH = "/callback";

    public static void main(String[] args) throws IOException {
        // Loopback only: authorization codes should not be reachable from the network.
        var address = new InetSocketAddress(InetAddress.getLoopbackAddress(), PORT);
        HttpServer server = HttpServer.create(address, 0);
        server.createContext("/", CallbackServer::handle);
        server.start();
        System.out.println("Listening on http://localhost:" + PORT + PATH + " (Ctrl+C to stop)");
    }

    private static void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!exchange.getRequestURI().getPath().equals(PATH)) {
                respond(exchange, 404, "<h1>Not found</h1>");
                return;
            }

            Map<String, String> params;
            try {
                params = parse(exchange.getRequestURI().getRawQuery());
                // Providers using response_mode=form_post send the parameters in the body.
                if (exchange.getRequestMethod().equals("POST")) {
                    byte[] body = exchange.getRequestBody().readAllBytes();
                    params.putAll(parse(new String(body, StandardCharsets.UTF_8)));
                }
            } catch (IllegalArgumentException e) {
                respond(exchange, 400, "<h1>Malformed parameters</h1>");
                return;
            }

            System.out.println("\nCallback received:");
            params.forEach((name, value) -> System.out.println("  " + name + " = " + value));

            respond(exchange, 200, page(params));
        }
    }

    private static Map<String, String> parse(String encoded) {
        Map<String, String> params = new LinkedHashMap<>();
        if (encoded == null || encoded.isBlank()) {
            return params;
        }
        for (String pair : encoded.split("&")) {
            String[] parts = pair.split("=", 2);
            params.put(decode(parts[0]), parts.length == 2 ? decode(parts[1]) : "");
        }
        return params;
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String page(Map<String, String> params) {
        String title = params.containsKey("error") ? "Authorization failed"
                : params.containsKey("code") ? "Authorization code received"
                : "Callback reached, but no code was sent";
        var html = new StringBuilder("<h1>" + title + "</h1>");
        params.forEach((name, value) -> html
                .append("<h3>").append(escape(name)).append("</h3>")
                .append("<textarea readonly rows=3 cols=90 onclick='this.select()'>")
                .append(escape(value)).append("</textarea>"));
        return html.toString();
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = ("<!DOCTYPE html><meta charset=utf-8><title>OAuth callback</title>"
                + "<body style='font-family:sans-serif;margin:2rem'>" + body)
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}

/*
 * Licensed under the EUPL, Version 1.2 or – as soon they will be approved by
 * the European Commission - subsequent versions of the EUPL (the "Licence");
 * You may not use this work except in compliance with the Licence.
 * You may obtain a copy of the Licence at:
 *
 *  https://joinup.ec.europa.eu/software/page/eupl
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the Licence is distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the Licence for the specific language governing permissions and
 * limitations under the Licence.
 */

package org.entur.demo.ukur.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.entur.demo.ukur.Application;
import org.entur.demo.ukur.entities.Subscription;
import org.entur.demo.ukur.services.MessageService;
import org.entur.demo.ukur.services.SubscriptionService;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Runs the real application over HTTP against a stub of the Ukur subscription API.
 */
public class WebFlowTest {

    private static final String SX_MESSAGE = "<PtSituationElement xmlns=\"http://www.siri.org.uk/siri\">" +
            "<SituationNumber>1</SituationNumber><Description>Early message</Description></PtSituationElement>";
    private static final Pattern PUSH_ADDRESS = Pattern.compile("\"pushAddress\"\\s*:\\s*\"([^\"]+)\"");

    private static final Pattern DURATION = Pattern.compile("(\"(?:heartbeatInterval|minimumDelay)\"\\s*:\\s*)\"(P[^\"]+)\"");

    private static final HttpClient client = HttpClient.newHttpClient();
    private static final AtomicInteger ids = new AtomicInteger();
    private static HttpServer ukur;
    private static ExecutorService ukurExecutor;
    private static ConfigurableApplicationContext app;
    private static String baseUrl;

    private static volatile boolean pushBeforeResponding;
    private static volatile boolean rejectSubscription;
    private static volatile String lastPushAddress;
    private static volatile String lastSubscriptionJson;
    private static volatile int earlyPushStatus;

    @BeforeClass
    public static void start() throws IOException {
        ukur = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        ukurExecutor = Executors.newCachedThreadPool();
        ukur.setExecutor(ukurExecutor);
        ukur.createContext("/subscription", WebFlowTest::handleUkurRequest);
        ukur.start();

        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        baseUrl = "http://localhost:" + port + "/";
        app = SpringApplication.run(Application.class,
                "--server.port=" + port,
                "--push.baseurl=" + baseUrl + "push/",
                "--public.host=127.0.0.1", //baseUrl uses localhost, so both ways in can be tested
                "--ukur.subscription.url=http://localhost:" + ukur.getAddress().getPort() + "/subscription");
    }

    @AfterClass
    public static void stop() {
        if (app != null) app.close();
        if (ukur != null) ukur.stop(0);
        if (ukurExecutor != null) ukurExecutor.shutdownNow();
    }

    @Before
    public void resetStub() {
        pushBeforeResponding = false;
        rejectSubscription = false;
        lastPushAddress = null;
        lastSubscriptionJson = null;
        earlyPushStatus = 0;
    }

    @Test
    public void addingCriteriaKeepsTheRestOfTheForm() throws Exception {
        assertCriteriaAdded("addFrom", "from_value", "fromStopPoints");
        assertCriteriaAdded("addTo", "to_value", "toStopPoints");
        assertCriteriaAdded("addLineRef", "lineref_value", "lineRefs");
        assertCriteriaAdded("addCodespace", "codespace_value", "codespaces");
    }

    @Test
    public void removingCriteriaKeepsTheRestOfTheForm() throws Exception {
        assertCriteriaRemoved("removeFrom", "fromStopPoints");
        assertCriteriaRemoved("removeTo", "toStopPoints");
        assertCriteriaRemoved("removeLineRef", "lineRefs");
        assertCriteriaRemoved("removeCodespace", "codespaces");
    }

    @Test
    public void redirectsAreRelativeSoTheyWorkBehindTheApiProxy() throws Exception {
        for (String ui : new String[]{"", "modern/"}) {
            String name = "redirect " + ui;
            assertRedirect("subscriptions", post(ui + "subscriptions", "save", "", "name", name, "lineRefs[0]", "RUT:Line:1"));
            Subscription added = findByName(name);
            assertNotNull(added);
            String id = added.getId();
            assertRedirect("messages?id=" + id, post(ui + "messages", "delete", "true", "id", id));
            assertRedirect("subscriptions", post(ui + "subscriptions", "deleteSubscriptionId", id));
        }
    }

    @Test
    public void landingPageLinksAreRelative() throws Exception {
        String body = get("").body();
        assertTrue(body.contains("href=\"subscriptions\""));
        assertTrue(body.contains("href=\"modern/subscriptions\""));
        assertFalse(body.contains("href=\"/"));
    }

    @Test
    public void landingPageSetsBaseBeforeAnyLinkSoItWorksWithoutTrailingSlash() throws Exception {
        String body = get("").body();
        int base = body.indexOf("document.createElement('base')");
        assertTrue(base > 0);
        assertTrue(base < body.indexOf("href="));
    }

    @Test
    public void pushArrivingBeforeUkurRespondsIsKept() throws Exception {
        pushBeforeResponding = true;
        Subscription subscription = subscription("early push");

        assertTrue(app.getBean(SubscriptionService.class).add(subscription));

        assertEquals(200, earlyPushStatus);
        Subscription added = findByName("early push");
        assertEquals("Early message",
                app.getBean(MessageService.class).getMessages(added.getId()).iterator().next().getHumanReadable());
    }

    @Test
    public void pushForRejectedSubscriptionIsAnsweredWithResetContent() throws Exception {
        rejectSubscription = true;

        assertFalse(app.getBean(SubscriptionService.class).add(subscription("rejected")));

        assertEquals(205, push(lastPushAddress));
    }

    @Test
    public void durationsFromUkurAreShownTheWayTheyWereEntered() throws Exception {
        Subscription subscription = subscription("durations");
        subscription.setHeartbeatInterval("PT1H");
        subscription.setMinimumDelay("PT5M");

        assertTrue(app.getBean(SubscriptionService.class).add(subscription));

        Subscription added = findByName("durations");
        assertTrue(added.toXML(), added.toXML().contains("<HeartbeatInterval>PT1H</HeartbeatInterval>"));
        assertEquals("PT1H", added.getHeartbeatInterval());
        assertEquals("PT5M", added.getMinimumDelay());
    }

    @Test
    public void openingALinkNeverChangesAnything() throws Exception {
        for (String ui : new String[]{"", "modern/"}) {
            String name = "links " + ui;
            post(ui + "subscriptions", "save", "", "name", name, "lineRefs[0]", "RUT:Line:1");
            String id = findByName(name).getId();
            assertEquals(200, push(findByName(name).getPushAddress()));

            assertEquals(200, get(ui + "messages?delete=true&id=" + id).statusCode());
            assertEquals(1, app.getBean(MessageService.class).getMessageCount(id));
            assertEquals(200, get(ui + "subscriptions?deleteSubscriptionId=" + id).statusCode());
            assertNotNull(findByName(name));
            get(ui + "subscriptions?save=&name=from-link&lineRefs%5B0%5D=RUT:Line:1");
            assertNull(findByName("from-link"));

            assertTrue(get(ui + "subscriptions").body().contains("<button type=\"submit\" name=\"deleteSubscriptionId\" value=\"" + id + "\""));
            assertTrue(get(ui + "messages?id=" + id).body().contains("<button type=\"submit\" name=\"delete\" value=\"true\""));
        }
    }

    @Test
    public void formCannotSetIdOrPushAddress() throws Exception {
        for (String ui : new String[]{"", "modern/"}) {
            post(ui + "subscriptions", "save", "", "name", "forged " + ui, "lineRefs[0]", "RUT:Line:1", "id", "forged-id",
                    "pushId", "forged-push", "pushAddress", "http://forged");
            assertNotNull(findByName("forged " + ui));
            assertFalse(lastSubscriptionJson, lastSubscriptionJson.contains("forged-") || lastSubscriptionJson.contains("http://forged"));
        }
    }

    @Test
    public void pushAndClearAllAreRefusedOnThePublicHost() throws Exception {
        SubscriptionService subscriptions = app.getBean(SubscriptionService.class);
        assertTrue(subscriptions.add(subscription("public host")));
        Subscription added = findByName("public host");
        assertEquals(200, push(added.getPushAddress()));
        String publicUrl = baseUrl.replace("localhost", "127.0.0.1");

        for (String path : new String[]{"push/", "push;a/", "%70ush/"}) {
            assertEquals(path, 403, push(publicUrl + path + added.getPushId()));
        }
        assertEquals(403, clearAll(publicUrl));
        assertEquals(1, app.getBean(MessageService.class).getMessageCount(added.getId()));

        assertEquals(200, client.send(HttpRequest.newBuilder(URI.create(publicUrl + "subscriptions")).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(200, clearAll(baseUrl));
        assertEquals(0, app.getBean(MessageService.class).getMessageCount(added.getId()));
    }

    @Test
    public void tooLargeMessagesAreRefused() throws Exception {
        assertTrue(app.getBean(SubscriptionService.class).add(subscription("large")));
        Subscription added = findByName("large");
        byte[] message = SX_MESSAGE.replace("Early message", "x".repeat(3_000_000)).getBytes(StandardCharsets.UTF_8);

        assertEquals(413, push(added.getPushAddress(), HttpRequest.BodyPublishers.ofByteArray(message)));
        //without Content-Length
        assertEquals(413, push(added.getPushAddress(), HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(message))));
        assertEquals(0, app.getBean(MessageService.class).getMessageCount(added.getId()));
    }

    private void assertCriteriaAdded(String action, String valueParam, String field) throws Exception {
        HttpResponse<String> response = post("subscriptions", "name", "Mine", field + "[0]", "first",
                valueParam, "second", action, "");
        assertEquals(action, 200, response.statusCode());
        assertInput(response.body(), "name", "Mine");
        assertInput(response.body(), field + "[0]", "first");
        assertInput(response.body(), field + "[1]", "second");
    }

    private void assertCriteriaRemoved(String action, String field) throws Exception {
        HttpResponse<String> response = post("subscriptions", "name", "Mine", field + "[0]", "first",
                field + "[1]", "second", action, "0");
        assertEquals(action, 200, response.statusCode());
        assertInput(response.body(), "name", "Mine");
        assertInput(response.body(), field + "[0]", "second");
        assertFalse(response.body().contains("name=\"" + field + "[1]\""));
    }

    private void assertInput(String body, String name, String value) {
        Matcher input = Pattern.compile("<input[^>]*name=\"" + Pattern.quote(name) + "\"[^>]*>").matcher(body);
        assertTrue("No input named " + name, input.find());
        assertTrue(input.group(), input.group().contains("value=\"" + value + "\""));
    }

    private void assertRedirect(String location, HttpResponse<String> response) {
        assertEquals(302, response.statusCode());
        assertEquals(location, response.headers().firstValue("Location").orElse(null));
    }

    private Subscription subscription(String name) {
        Subscription subscription = new Subscription();
        subscription.setName(name);
        subscription.addLineRef("RUT:Line:1");
        return subscription;
    }

    private Subscription findByName(String name) {
        return app.getBean(SubscriptionService.class).list().stream()
                .filter(s -> name.equals(s.getName())).findFirst().orElse(null);
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(baseUrl + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String path, String... params) throws Exception {
        StringBuilder form = new StringBuilder();
        for (int i = 0; i < params.length; i += 2) {
            form.append(i == 0 ? "" : "&").append(URLEncoder.encode(params[i], StandardCharsets.UTF_8))
                    .append('=').append(URLEncoder.encode(params[i + 1], StandardCharsets.UTF_8));
        }
        return client.send(HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form.toString())).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static int push(String pushAddress) throws IOException, InterruptedException {
        return push(pushAddress, HttpRequest.BodyPublishers.ofString(SX_MESSAGE));
    }

    private static int push(String pushAddress, HttpRequest.BodyPublisher body) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(URI.create(pushAddress + "/sx"))
                .version(HttpClient.Version.HTTP_1_1)
                .header("Content-Type", "application/xml")
                .POST(body).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static int clearAll(String url) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(URI.create(url + "clearAllMessages")).DELETE().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static void handleUkurRequest(HttpExchange exchange) throws IOException {
        try (exchange) {
            String json = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(204, -1);
                return;
            }
            lastSubscriptionJson = json;
            Matcher pushAddress = PUSH_ADDRESS.matcher(json);
            if (pushAddress.find()) {
                lastPushAddress = pushAddress.group(1);
            }
            if (pushBeforeResponding) {
                try {
                    earlyPushStatus = push(lastPushAddress);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (rejectSubscription) {
                exchange.sendResponseHeaders(500, -1);
                return;
            }
            //Ukur answers with durations as seconds, no matter how they were sent
            json = DURATION.matcher(json).replaceAll(m -> m.group(1) + Duration.parse(m.group(2)).toSeconds() + ".000000000");
            byte[] response = json.replaceFirst("\"id\"\\s*:\\s*null", "\"id\":\"sub-" + ids.incrementAndGet() + "\"")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
        }
    }
}

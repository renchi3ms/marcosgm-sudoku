import com.server.Main;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Smoke test headless del flujo "sudoku completat -> reset".
 *
 * 1. Arrenca el servidor en un port de prova.
 * 2. Connecta un client i s'identifica (hello).
 * 3. Rep el "puzzle" (estat del tauler) i, mirant sudoku.json, dedueix la solucio.
 * 4. Envia tots els encerts (omple totes les caselles buides correctament).
 * 5. Espera que el servidor dicti un missatge {"type":"reset"} (a ~2 s del ultim).
 */
public class ResetFlowTest {

    static final int PORT = 4123;
    static final CountDownLatch puzzleLatch = new CountDownLatch(1);
    static final CountDownLatch resetLatch = new CountDownLatch(1);

    static volatile String boardSnapshot = null;
    static volatile boolean sawReset = false;

    public static void main(String[] args) throws Exception {
        Main server = new Main(new InetSocketAddress("localhost", PORT));
        server.start();
        Thread.sleep(1500); // deixar arrencar el servidor

        final String[] solutionHolder = new String[1];
        WebSocketClient client = new WebSocketClient(new URI("ws://localhost:" + PORT)) {
            @Override
            public void onOpen(ServerHandshake h) {
                System.out.println("[client] open");
                send(new JSONObject().put("type", "hello").put("name", "").toString());
            }

            @Override
            public void onMessage(String message) {
                JSONObject obj = new JSONObject(message);
                String type = obj.optString("type", "");
                System.out.println("[client] recv type=" + type);
                if ("puzzle".equals(type)) {
                    boardSnapshot = obj.getString("puzzle");
                    puzzleLatch.countDown();
                } else if ("reset".equals(type)) {
                    sawReset = true;
                    resetLatch.countDown();
                }
            }

            @Override
            public void onClose(int code, String reason, boolean remote) { }

            @Override
            public void onError(Exception ex) { ex.printStackTrace(); }
        };
        client.setConnectionLostTimeout(0);
        client.connectBlocking(5, TimeUnit.SECONDS);

        if (!puzzleLatch.await(5, TimeUnit.SECONDS)) {
            System.out.println("FAIL: no s'ha rebut el 'puzzle' inicial");
            server.stop();
            System.exit(1);
        }
        System.out.println("[client] puzzle rebut: " + boardSnapshot);

        // Carregar sudoku.json (classpath) i trobar la solucio del puzzle escollit.
        String json;
        try (InputStream in = Main.class.getResourceAsStream("/assets/sudoku.json")) {
            json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        JSONArray sudokus = new JSONArray(json);
        String solution = null;
        for (int i = 0; i < sudokus.length(); i++) {
            JSONObject g = sudokus.getJSONObject(i);
            if (g.getString("puzzle").equals(boardSnapshot)) {
                solution = g.getString("solution");
                break;
            }
        }
        if (solution == null) {
            System.out.println("FAIL: no s'ha trobat la solucio per al puzzle escollit");
            server.stop();
            System.exit(1);
        }

        // Omplir totes les caselles buides amb el nombre correcte.
        int sent = 0;
        for (int i = 0; i < 81; i++) {
            if (boardSnapshot.charAt(i) == '0') {
                int row = i / 9, col = i % 9;
                int value = Character.getNumericValue(solution.charAt(i));
                client.send(new JSONObject()
                        .put("type", "try").put("row", row).put("col", col).put("value", value)
                        .toString());
                sent++;
            }
        }
        System.out.println("[client] enviats " + sent + " encerts; esperant 'reset' ...");

        boolean gotReset = resetLatch.await(6, TimeUnit.SECONDS);
        System.out.println(gotReset ? "PASS: s'ha rebut 'reset' despres de completar el sudoku"
                                   : "FAIL: no s'ha rebut 'reset'");
        client.close();
        server.stop();
        System.exit(gotReset ? 0 : 2);
    }
}

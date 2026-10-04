package com.server;

import org.java_websocket.server.WebSocketServer;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.exceptions.WebsocketNotConnectedException;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Servidor WebSocket que dicta la partida de sudoku cooperatiu, sense REPL.
 *
 * El servidor llegeix el puzzle i la seua solucio des de
 * src/main/resources/assets/sudoku.json (classpath /assets/sudoku.json) i valida
 * cada intent dels clients contra la solucio.
 *
 * Missatges suportats:
 *  - try (client -> servidor): intent de nombre {"type":"try","row":r,"col":c,"value":n}
 *  - broadcast (servidor -> tots): nombre correcte, es dicta a tots els clients
 *  - private (servidor -> emissor): nombre incorrecte, nomes al jugador que ha fallat
 *  - error: missatge de control
 */
public class Main extends WebSocketServer {

    /** Port per defecte on escolta el servidor. */
    public static final int DEFAULT_PORT = 3000;

    /** Llista de noms disponibles per als clients connectats. */
    private static final List<String> CHARACTER_NAMES = Arrays.asList(
        "Mario", "Luigi", "Peach", "Toad", "Bowser", "Wario", "Zelda", "Link"
    );

    // Claus JSON
    private static final String K_TYPE = "type";
    private static final String K_MESSAGE = "message";
    private static final String K_ORIGIN = "origin";
    private static final String K_ROW = "row";
    private static final String K_COL = "col";
    private static final String K_VALUE = "value";
    private static final String K_PUZZLE = "puzzle";
    private static final String K_NAME = "name";
    private static final String K_SCORE = "score";
    private static final String K_SCOREBOARD = "scoreboard";

    // Tipus de missatge
    private static final String T_TRY = "try";
    private static final String T_PUZZLE = "puzzle";
    private static final String T_BROADCAST = "broadcast";
    private static final String T_PRIVATE = "private";
    private static final String T_ERROR = "error";
    private static final String T_HELLO = "hello";
    private static final String T_RESET = "reset";

    /** Registre de clients i assignació de noms (pool integrat). */
    private final ClientRegistry clients;

    /** Puzzle (sudoku sense resoldre) de 81 caracters; '0' = casella lliure. */
    private String puzzle;

    /** Solucio del sudoku de 81 caracters; la casella (r,c) es valida contra solution[r*9+c]. */
    private String solution;

    /**
     * Estat corrent del tauler (81 caracters): pistes inicials + encerts ja dictats.
     * S'envia sencer als clients que es connecten perque veguen la partida ja avançada.
     */
    private char[] board;

    /** Bloqueig per protegir les lectures/escriptures del tauler entre fils. */
    private final Object boardLock = new Object();

    /** Evita reprogramar el reset si el tauler ja s'ha completat (una sola vegada per partida). */
    private volatile boolean roundOver = false;

    /** Scheduler per programar la carrega del seguent sudoku pocs segons despres de completar-lo. */
    private final ScheduledExecutorService resetScheduler = Executors.newSingleThreadScheduledExecutor();

    /**
     * Crea un servidor WebSocket que escolta a l'adreça indicada.
     *
     * @param address adreça i port d'escolta del servidor
     */
    public Main(InetSocketAddress address) {
        super(address);
        this.clients = new ClientRegistry(CHARACTER_NAMES);
        loadPuzzle();
    }

    /**
     * Carrega el puzzle i la seua solucio des de /assets/sudoku.json (classpath).
     *
     * El fitxer conté un array JSON d'objectes {"puzzle":"81 caracters",
     * "solution":"81 caracters"}. Se n'tria un a l'atzar i es guarden les dues
     * cadenes de 81 caracters en els atributs privats {@link #puzzle} i
     * {@link #solution}. El servidor NO genera cap sudoku: sempre en llegeix un
     * del fitxer.
     */
    private void loadPuzzle() {
        String json;
        try (InputStream in = Main.class.getResourceAsStream("/assets/sudoku.json")) {
            if (in == null) {
                throw new IllegalStateException("No s'ha trobat el recurs /assets/sudoku.json");
            }
            json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new UncheckedIOException("Error llegint /assets/sudoku.json", e);
        }

        JSONArray sudokus = new JSONArray(json);
        if (sudokus.isEmpty()) {
            throw new IllegalStateException("sudoku.json buit");
        }

        // Tria un sudoku a l'atzar i guarda'n el puzzle i la solucio (cadenes de 81 caracters).
        int idx = java.util.concurrent.ThreadLocalRandom.current().nextInt(sudokus.length());
        JSONObject game = sudokus.getJSONObject(idx);
        this.puzzle = game.getString("puzzle");
        this.solution = game.getString("solution");
        this.board = this.puzzle.toCharArray();
        System.out.println("Sudoku carregat (índex " + idx + " de " + sudokus.length() + "):");
        System.out.println("  puzzle   = " + puzzle);
        System.out.println("  solution = " + solution);
    }

    // ----------------- Helpers JSON -----------------

    /**
     * Crea un objecte JSON amb el camp type inicialitzat.
     *
     * @param type valor per a type
     * @return instància de JSONObject amb el tipus establert
     */
    private static JSONObject msg(String type) {
        return new JSONObject().put(K_TYPE, type);
    }

    /**
     * Afegeix clau-valor al JSONObject si el valor no és null.
     *
     * @param o objecte JSON destí
     * @param k clau
     * @param v valor (ignorat si és null)
     */
    private static void put(JSONObject o, String k, Object v) {
        if (v != null) o.put(k, v);
    }

    /**
     * Envia de forma segura un payload i, si el socket no està connectat,
     * el neteja del registre.
     *
     * @param to socket destinatari
     * @param payload cadena JSON a enviar
     */
    private void sendSafe(WebSocket to, String payload) {
        if (to == null) return;
        try {
            to.send(payload);
        } catch (WebsocketNotConnectedException e) {
            String name = clients.cleanupDisconnected(to);
            System.out.println("Client desconnectat durant send: " + name);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /**
     * Envia un missatge a tots els clients connectats, inclòs l'emissor.
     *
     * @param payload cadena JSON a enviar
     */
    private void broadcastToAll(String payload) {
        for (Map.Entry<WebSocket, String> e : clients.snapshot().entrySet()) {
            sendSafe(e.getKey(), payload);
        }
    }

    // ----------------- WebSocketServer overrides -----------------

    /** No fa res: l'assignacio de nom es fa quan el client envia el seu "hello". */
    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        System.out.println("Client connectat (esperant hello): " + conn.getRemoteSocketAddress());
    }

    /**
     * Assigna un nom al client (reutilitzant el demanat si ja tenia puntuacio),
     * li envia l'estat del tauler i el marcador, i dicta la connexio a tots.
     *
     * @param conn socket del client
     * @param requestedName nom demanat pel client (pot ser null o buit)
     */
    private void joinGame(WebSocket conn, String requestedName) {
        String name = clients.add(conn, requestedName);
        System.out.println("Client connectat: " + name);
        // Envia l'estat actual del tauler (pistes + encerts ja resos) i el marcador.
        String boardSnapshot;
        synchronized (boardLock) {
            boardSnapshot = new String(board);
        }
        sendSafe(conn, msg(T_PUZZLE)
                .put(K_PUZZLE, boardSnapshot)
                .put(K_NAME, name)
                .put(K_SCOREBOARD, clients.scoreboard())
                .toString());
        broadcastToAll(msg(T_BROADCAST)
                .put(K_ORIGIN, "server")
                .put(K_MESSAGE, name + " s'ha connectat")
                .toString());
    }

    /** Elimina el client del registre i dicta la desconnexio a tots. */
    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        String name = clients.remove(conn);
        System.out.println("Client desconnectat: " + name);
        broadcastToAll(msg(T_BROADCAST)
                .put(K_ORIGIN, "server")
                .put(K_MESSAGE, name + " s'ha desconnectat")
                .toString());
    }

    /**
     * Processa un intent de nombre ("try") del client:
     *  - si el nombre és correcte, es dicta a tots amb un "broadcast"
     *  - si és incorrecte, es respon amb un "private" només a l'emissor
     */
    @Override
    public void onMessage(WebSocket conn, String message) {
        String origin = clients.nameBySocket(conn);
        JSONObject obj;
        try {
            obj = new JSONObject(message);
        } catch (Exception ex) {
            sendSafe(conn, msg(T_ERROR).put(K_MESSAGE, "JSON invàlid").toString());
            return;
        }

        String type = obj.optString(K_TYPE, "");
        switch (type) {
            case T_HELLO -> {
                // El client s'identifica: s'assigna el nom (reutilitzant la seua
                // puntuació si ja havia jugat abans) i rep tauler + marcador.
                joinGame(conn, obj.optString(K_NAME, ""));
            }
            case T_TRY -> {
                if (origin == null) {
                    // Arriba un "try" sense "hello" previ: se li assigna un nom ara.
                    joinGame(conn, "");
                    origin = clients.nameBySocket(conn);
                }
                int row = obj.optInt(K_ROW, -1);
                int col = obj.optInt(K_COL, -1);
                int value = obj.optInt(K_VALUE, -1);

                if (row < 0 || row > 8 || col < 0 || col > 8 || value < 1 || value > 9) {
                    sendSafe(conn, msg(T_ERROR).put(K_MESSAGE, "Intent invàlid").toString());
                    return;
                }

                synchronized (boardLock) {
                    if (board[row * 9 + col] != '0') {
                        return; // casella ja resolta: no es torna a dictar
                    }
                }

                if (solution.charAt(row * 9 + col) == Character.forDigit(value, 10)) {
                    synchronized (boardLock) {
                        board[row * 9 + col] = Character.forDigit(value, 10);
                    }
                    int newScore = clients.addScore(origin, 1);
                    String txt = origin + " ha posat el " + value + " a la casella (" + row + "," + col + ")";
                    JSONObject rst = msg(T_BROADCAST)
                            .put(K_ORIGIN, origin)
                            .put(K_MESSAGE, txt)
                            .put(K_ROW, row)
                            .put(K_COL, col)
                            .put(K_VALUE, value)
                            .put(K_SCORE, newScore)
                            .put(K_SCOREBOARD, clients.scoreboard());
                    broadcastToAll(rst.toString());

                    // Si ja no queda cap casella lliure, la partida ha acabat: es
                    // programa carregar un sudoku nou d'aqui a 2 segons (una sola vegada).
                    boolean complete;
                    synchronized (boardLock) {
                        complete = new String(board).indexOf('0') == -1;
                    }
                    if (complete && !roundOver) {
                        roundOver = true;
                        System.out.println("Sudoku completat: nou sudoku en 2 s");
                        resetScheduler.schedule(this::startNewRound, 2, TimeUnit.SECONDS);
                    }
                } else {
                    String txt = "Nombre incorrecte a la casella (" + row + "," + col + ")";
                    sendSafe(conn, msg(T_PRIVATE)
                            .put(K_MESSAGE, txt)
                            .put(K_ROW, row)
                            .put(K_COL, col)
                            .toString());
                }
            }
            default -> {
                sendSafe(conn, msg(T_ERROR).put(K_MESSAGE, "Tipus desconegut: " + type).toString());
            }
        }
    }

    /**
     * Carrega un sudoku nou, buida el marcador i avisa tots els clients perquè
     * tornen a la pantalla de configuracio. S'executa des del {@link #resetScheduler}.
     */
    private void startNewRound() {
        try {
            synchronized (boardLock) {
                loadPuzzle();
            }
            clients.clearScores();
            roundOver = false;
            broadcastToAll(msg(T_RESET)
                    .put(K_MESSAGE, "Sudoku completat: tornant a la configuracio")
                    .toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /** Log d'error global o de socket concret; allibera el socket si ja està caigut. */
    @Override
    public void onError(WebSocket conn, Exception ex) {
        ex.printStackTrace();
        if (conn != null && conn.isClosed()) {
            String name = clients.cleanupDisconnected(conn);
            if (name != null) {
                System.out.println("Client alliberat des d'onError: " + name);
            }
        }
    }

    /** Arrencada: log i configuració del timeout de connexió perduda. */
    @Override
    public void onStart() {
        System.out.println("Servidor WebSocket engegat al port: " + getPort());
        // Detecció ràpida de connexions perdudes: allibera el nom pocs segons
        // després que un client caigui (abans trigava massa a alliberar el nom).
        setConnectionLostTimeout(15);
    }

    // ----------------- Lifecycle util -----------------

    /**
     * Registra un shutdown hook per aturar netament el servidor en finalitzar el procés.
     *
     * @param server instància a aturar
     */
    private static void registerShutdownHook(Main server) {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("Aturant servidor (shutdown hook)...");
            try {
                server.stop(1000);
            } catch (InterruptedException e) {
                e.printStackTrace();
                Thread.currentThread().interrupt();
            }
            System.out.println("Servidor aturat.");
        }));
    }

    /**
     * Bloqueja el fil principal indefinidament fins que sigui interromput.
     * Útil per mantenir viu el procés sense REPL.
     */
    private static void awaitForever() {
        CountDownLatch latch = new CountDownLatch(1);
        try {
            // CountDownLatch permet que el fil principal 
            // s'esperi indefinidament amb latch.await()
            latch.await();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Punt d'entrada: arrenca el servidor al port per defecte i espera senyals.
     *
     * @param args arguments de línia d'ordres (no utilitzats)
     */
    public static void main(String[] args) {
        Main server = new Main(new InetSocketAddress(DEFAULT_PORT));
        server.start();
        registerShutdownHook(server);

        System.out.println("Servidor WebSocket en execució al port " + DEFAULT_PORT + ". Prem Ctrl+C per aturar-lo.");
        awaitForever();
    }
}

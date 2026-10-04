package com.server;

import org.java_websocket.WebSocket;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Registre de clients connectats amb gestió interna del pool de noms.
 *
 * Manté dos mapes bidireccionals:
 * - WebSocket a nom de client
 * - Nom de client a WebSocket
 *
 * També integra la lògica d'un pool de noms disponibles. Quan un client es connecta,
 * se li assigna un nom lliure. Quan es desconnecta, el nom torna al pool per ser reutilitzat.
 *
 * Aquesta classe és segura per a ús concurrent gràcies a l'ús de ConcurrentHashMap
 * i ConcurrentLinkedQueue. Els mètodes que modifiquen el pool utilitzen sincronització
 * per garantir la coherència durant reinicialitzacions.
 */
final class ClientRegistry {

    /** Mapa de sockets a noms de client. */
    private final Map<WebSocket, String> bySocket = new ConcurrentHashMap<>();

    /** Mapa de noms de client a sockets. */
    private final Map<String, WebSocket> byName = new ConcurrentHashMap<>();

    /** Cua de noms disponibles per assignar. */
    private final Queue<String> pool = new ConcurrentLinkedQueue<>();

    /** Puntuació acumulada per nom de jugador (persisteix entre reconexions). */
    private final Map<String, Integer> scores = new ConcurrentHashMap<>();

    /** Llista base de noms per reomplir el pool quan s'esgoti. */
    private final List<String> seedNames;

    /**
     * Crea un nou registre amb el conjunt inicial de noms disponibles.
     *
     * @param seedNames llista inicial de noms per al pool
     */
    ClientRegistry(List<String> seedNames) {
        this.seedNames = seedNames;
        resetPool();
    }

    /**
     * Reinicia el pool de noms amb la llista inicial.
     * Aquest mètode és sincronitzat per evitar condicions de cursa durant el buidat i reompliment.
     */
    private synchronized void resetPool() {
        pool.clear();
        pool.addAll(seedNames);
    }

    /**
     * Extreu un nom disponible del pool. Si el pool està buit, es reinicia i es torna a intentar.
     *
     * @return un nom lliure extret del pool
     */
    private String takeOrRecycle() {
        String name = pool.poll();
        if (name == null) {
            resetPool();
            name = pool.poll();
        }
        return name;
    }

    /**
     * Retorna un nom al pool de disponibles.
     *
     * @param name el nom a retornar; si és null no es fa res
     */
    private void giveBack(String name) {
        if (name != null) {
            pool.offer(name);
        }
    }

    /**
     * Afegeix un client nou i li assigna un nom lliure.
     *
     * @param socket socket del client connectat
     * @return el nom assignat al client
     */
    String add(WebSocket socket) {
        return add(socket, null);
    }

    /**
     * Afegeix un client nou. Si demana un nom que ja era lliure (reconexio),
     * es reutilitza per conservar la seua puntuacio; si no, se li'n dona un de lliure.
     *
     * @param socket socket del client connectat
     * @param preferredName nom demanat (pot ser null o buit)
     * @return el nom assignat al client
     */
    String add(WebSocket socket, String preferredName) {
        String name = null;
        if (preferredName != null && !preferredName.isBlank() && !byName.containsKey(preferredName)) {
            // El client recorda el seu nom (reconexio): es reutilitza com a identitat
            // per conservar la seua puntuacio, sempre que ningun altre socket l'ocupi ara.
            name = preferredName;
        }
        if (name == null) {
            name = takeOrRecycle();
        }
        bySocket.put(socket, name);
        byName.put(name, socket);
        return name;
    }

    /**
     * Elimina un client del registre i retorna el nom al pool.
     *
     * @param socket socket del client a eliminar
     * @return el nom que estava assignat, o null si no existia
     */
    String remove(WebSocket socket) {
        String name = bySocket.remove(socket);
        if (name != null) {
            byName.remove(name);
            giveBack(name);
        }
        return name;
    }

    /**
     * Incrementa en 1 la puntuació d'un nom i retorna el total acumulat.
     *
     * @param name nom del jugador
     * @return puntuació després de sumar el punt
     */
    int addScore(String name, int points) {
        return scores.merge(name, points, Integer::sum);
    }

    /**
     * Retorna la puntuació acumulada d'un nom (0 si no en té).
     *
     * @param name nom del jugador
     * @return puntuació actual
     */
    int getScore(String name) {
        return scores.getOrDefault(name, 0);
    }

    /**
     * Construeix el marcador amb la puntuació de tots els noms amb puntuacio.
     *
     * @return JSONArray amb objectes {"name":..., "score":...}
     */
    JSONArray scoreboard() {
        JSONArray arr = new JSONArray();
        for (Map.Entry<String, Integer> e : scores.entrySet()) {
            arr.put(new JSONObject().put("name", e.getKey()).put("score", e.getValue()));
        }
        return arr;
    }

    /**
     * Buida totes les puntuacions acumulades (per començar un sudoku nou de zero).
     */
    void clearScores() {
        scores.clear();
    }

    /**
     * Obté el socket associat a un nom de client.
     *
     * @param name nom del client
     * @return socket associat o null si no existeix
     */
    WebSocket socketByName(String name) {
        return byName.get(name);
    }

    /**
     * Obté el nom associat a un socket.
     *
     * @param socket socket del client
     * @return nom del client o null si no existeix
     */
    String nameBySocket(WebSocket socket) {
        return bySocket.get(socket);
    }

    /**
     * Retorna la llista actual de noms de clients connectats en format JSONArray.
     *
     * @return JSONArray amb els noms dels clients actius
     */
    JSONArray currentNames() {
        JSONArray arr = new JSONArray();
        for (String n : byName.keySet()) {
            arr.put(n);
        }
        return arr;
    }

    /**
     * Neteja el registre per a un socket desconnectat.
     * Equivalent a remove(socket).
     *
     * @param socket socket desconnectat
     * @return nom del client eliminat o null si no existia
     */
    String cleanupDisconnected(WebSocket socket) {
        return remove(socket);
    }

    /**
     * Retorna una còpia immutable de l'estat actual del mapa socket a nom.
     * Útil per iteracions fora del lock intern sense risc de ConcurrentModification.
     *
     * @return mapa immutable de WebSocket a nom
     */
    Map<WebSocket, String> snapshot() {
        return Map.copyOf(bySocket);
    }
}

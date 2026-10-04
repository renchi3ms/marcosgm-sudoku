package com.clientFX;

import java.util.ArrayList;
import java.util.List;
import java.util.prefs.Preferences;

import org.json.JSONArray;
import org.json.JSONObject;

import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.util.Duration;

public class Main extends Application {

    public static UtilsWS wsClient;

    public static int port = 3000;
    public static String protocol = "http";
    public static String host = "localhost";
    public static String protocolWS = "ws";

    public static CtrlConfig ctrlConfig;
    public static CtrlSockets ctrlSockets;

    // Preferencies per recordar el nom del jugador entre connexions
    private static final Preferences prefs = Preferences.userNodeForPackage(Main.class);
    private static final String PREF_NAME = "playerName";

    public static void main(String[] args) {

        // Iniciar app JavaFX   
        launch(args);
    }
    
    @Override
    public void start(Stage stage) throws Exception {

        final int windowWidth = 400;
        final int windowHeight = 300;

        UtilsViews.parentContainer.setStyle("-fx-font: 14 arial;");
        UtilsViews.addView(getClass(), "ViewConfig", "/assets/viewConfig.fxml"); 
        UtilsViews.addView(getClass(), "ViewSockets", "/assets/viewSockets.fxml");

        ctrlConfig = (CtrlConfig) UtilsViews.getController("ViewConfig");
        ctrlSockets = (CtrlSockets) UtilsViews.getController("ViewSockets");

        Scene scene = new Scene(UtilsViews.parentContainer);
        
        stage.setScene(scene);
        stage.setTitle("JavaFX - NodeJS");
        stage.setMinWidth(windowWidth);
        stage.setMinHeight(windowHeight);
        stage.show();

        // Add icon only if not Mac
        if (!System.getProperty("os.name").contains("Mac")) {
            Image icon = new Image("file:/icons/icon.png");
            stage.getIcons().add(icon);
        }
    }


    @Override
    public void stop() { 
        if (wsClient != null) {
            wsClient.forceExit();
        }
        System.exit(0); // Kill all executor services
    }

    public static void pauseDuring(long milliseconds, Runnable action) {
        PauseTransition pause = new PauseTransition(Duration.millis(milliseconds));
        pause.setOnFinished(event -> Platform.runLater(action));
        pause.play();
    }

    public static <T> List<T> jsonArrayToList(JSONArray array, Class<T> clazz) {
        List<T> list = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            T value = clazz.cast(array.get(i));
            list.add(value);
        }
        return list;
    }

    public static void connectToServer() {

        ctrlConfig.txtMessage.setTextFill(Color.BLACK);
        ctrlConfig.txtMessage.setText("Connecting ...");
    
        pauseDuring(1500, () -> { // Give time to show connecting message ...

            String protocol = ctrlConfig.txtProtocol.getText();
            String host = ctrlConfig.txtHost.getText();
            String port = ctrlConfig.txtPort.getText();
            wsClient = UtilsWS.getSharedInstance(protocol + "://" + host + ":" + port);
    
            // Platform.runlater assegura que el codi s'executi 
            // al fil de la UI, per evitar problemes de concurrència amb JavaFX
            wsClient.onMessage((response) -> { Platform.runLater(() -> { wsMessage(response); }); });
            wsClient.onError((response) -> { Platform.runLater(() -> { wsError(response); }); });

            // En obrir (i en cada reconnexio) ens identifiquem amb el nom recordat,
            // aixi el servidor reutilitza la nostra puntuacio si ja havíem jugat.
            Runnable toGameView = () -> {
                if (!"ViewSockets".equals(UtilsViews.getActiveView())) {
                    UtilsViews.setViewAnimating("ViewSockets");
                }
            };
            wsClient.onOpen((response) -> {
                Platform.runLater(() -> {
                    sendHello();
                    toGameView.run();
                });
            });

            // Canvi de vista en cuanto se establece la conexion (ya no hace falta
            // esperar un mensaje del servidor para salir de la pantalla de config)
            if (wsClient.isOpen()) {
                Platform.runLater(() -> {
                    sendHello();
                    toGameView.run();
                });
            }
        });
    }

    // Envia el nom del jugador (recordat entre connexions) per conservar la puntuacio.
    // Si no en te cap, l'envia buit i deixa que el servidor li'n assigne un de la llista.
    private static void sendHello() {
        String name = prefs.get(PREF_NAME, "");
        JSONObject hello = new JSONObject().put("type", "hello").put("name", name);
        wsClient.safeSend(hello.toString());
        System.out.println("Send WebSocket: " + hello.toString());
    }
   
    private static void wsMessage(String response) {
        JSONObject msgObj = new JSONObject(response);
        String type = msgObj.optString("type", "");

        // Sudoku completat: tornem a la pantalla de configuracio, tanquem la connexio
        // i esborrem el nom recordat, de manera que el seguent "Connect" cree una
        // partida nova (identitat nova i marcador a zero).
        if ("reset".equals(type)) {
            UtilsViews.setViewAnimating("ViewConfig");
            prefs.remove(PREF_NAME);
            if (wsClient != null) {
                wsClient.disconnect();
            }
            ctrlSockets.resetBoard();
            return;
        }

        // Fer aquí els canvis a la interficie
        if (!"ViewSockets".equals(UtilsViews.getActiveView())) {
            UtilsViews.setViewAnimating("ViewSockets");
        }
        // Recordem el nom que el servidor ens ha assignat (primer lliure de la llista)
        // per reutilitzar-lo en reconexions i conservar la puntuacio.
        if ("puzzle".equals(type) && msgObj.has("name")) {
            prefs.put(PREF_NAME, msgObj.getString("name"));
        }
        ctrlSockets.receiveMessage(msgObj);
    }

    private static void wsError(String response) {

        String connectionRefused = "Connection refused";
        if (response.indexOf(connectionRefused) != -1) {
            ctrlConfig.txtMessage.setTextFill(Color.RED);
            ctrlConfig.txtMessage.setText(connectionRefused);
            pauseDuring(1500, () -> {
                ctrlConfig.txtMessage.setText("");
            });
        }
    }
}

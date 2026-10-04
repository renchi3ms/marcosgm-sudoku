package com.clientFX;

import java.net.URL;
import java.util.ResourceBundle;

import org.json.JSONArray;
import org.json.JSONObject;

import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.geometry.Pos;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;

public class CtrlSockets implements Initializable {

    @FXML
    private GridPane sudokuGrid;

    @FXML
    private TextArea txtArea;

    @FXML
    private ListView<String> listScores;

    private final TextField[][] cells = new TextField[9][9];

    private String playerName = "";

    @Override
    public void initialize(URL url, ResourceBundle rb) {

        // Create the 81 number cells of the sudoku board
        for (int r = 0; r < 9; r++) {
            for (int c = 0; c < 9; c++) {
                TextField cell = new TextField();
                cell.setAlignment(Pos.CENTER);
                cell.setMaxWidth(Double.MAX_VALUE);

                final int row = r, col = c;
                cell.setOnAction((event) -> sendTry(row, col, cell));

                cells[r][c] = cell;
                sudokuGrid.add(cell, c, r);
            }
        }
    }

    // Send a "try" message when the player types a number and presses enter
    private void sendTry(int row, int col, TextField cell) {
        String txt = cell.getText().trim();
        if (txt.isEmpty()) {
            return;
        }

        try {
            int value = Integer.parseInt(txt);
            if (value < 1 || value > 9) {
                cell.clear();
                return;
            }

            JSONObject obj = new JSONObject();
            obj.put("type", "try");
            obj.put("row", row);
            obj.put("col", col);
            obj.put("value", value);

            Main.wsClient.safeSend(obj.toString());
            System.out.println("Send WebSocket: " + obj.toString());
        } catch (NumberFormatException e) {
            cell.clear();
        }
    }

    // Main wsClient calls this method when receiving a message
    public void receiveMessage(JSONObject messageObj) {
        System.out.println("Receive WebSocket: " + messageObj.toString());
        String type = messageObj.getString("type");
        int row = messageObj.optInt("row", -1);
        int col = messageObj.optInt("col", -1);

        if (type.equals("puzzle")) {
            // Pinta les pistes del puzzle (digits != 0) i les bloquea per a tots.
            // Primer es neteja tot el tauler perque un sudoku nou (o una reconexio
            // a mig partida) no herete els numeros de la partida anterior.
            clearCells();
            String puzzle = messageObj.getString("puzzle");
            for (int i = 0; i < 81; i++) {
                char ch = puzzle.charAt(i);
                if (ch != '0') {
                    int r = i / 9, c = i % 9;
                    TextField cell = cells[r][c];
                    cell.setText(String.valueOf(ch));
                    cell.setEditable(false);
                }
            }
            // Nom propi i marcador inicial del jugador que acaba d'entrar
            this.playerName = messageObj.optString("name", "");
            refreshScoreboard(messageObj.optJSONArray("scoreboard"));

        } else if (type.equals("broadcast")) {
            // Correct number: fill the cell and lock it for everyone
            if (row >= 0 && col >= 0) {
                TextField cell = cells[row][col];
                cell.setText(String.valueOf(messageObj.getInt("value")));
                cell.setEditable(false);
            }
            txtArea.appendText("\n\nBroadcast: " + messageObj.getString("message"));
            refreshScoreboard(messageObj.optJSONArray("scoreboard"));

        } else if (type.equals("private")) {
            // Wrong number: clear the cell of the player who tried it
            if (row >= 0 && col >= 0) {
                cells[row][col].clear();
            }
            txtArea.appendText("\n\n[Error]: " + messageObj.getString("message"));

        } else if (type.equals("error")) {
            txtArea.appendText("\n\n[Error]: " + messageObj.getString("message"));
        }
    }

    // Refreshes the scoreboard ListView with "name: score" entries, marking the own player
    private void refreshScoreboard(JSONArray scoreboard) {
        if (scoreboard == null || listScores == null) {
            return;
        }
        listScores.getItems().clear();
        for (int i = 0; i < scoreboard.length(); i++) {
            JSONObject e = scoreboard.getJSONObject(i);
            String name = e.getString("name");
            int score = e.getInt("score");
            String line = name + ": " + score;
            if (name.equals(playerName)) {
                line = "> " + line + " (tu)";
            }
            listScores.getItems().add(line);
        }
    }

    // Neteja les 81 caselles: text buit i tornant-les a fer editables
    private void clearCells() {
        for (int r = 0; r < 9; r++) {
            for (int c = 0; c < 9; c++) {
                TextField cell = cells[r][c];
                cell.clear();
                cell.setEditable(true);
            }
        }
    }

    // Reinicia tauler, marcador i registre de missatges per comencar un sudoku nou
    public void resetBoard() {
        clearCells();
        if (listScores != null) {
            listScores.getItems().clear();
        }
        txtArea.clear();
        this.playerName = "";
    }
}

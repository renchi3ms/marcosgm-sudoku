# PLAN.md — Rejilla de celdas Sudoku (try/solved) con validación cooperativa

**ESTADO: TODO APLICADO** (FXML + Java según este checklist; verificado con `mvn clean test-compile`).

Cambios FXML aplicados:
- `viewSockets.fxml`: celdas de la rejilla a 40x40 px.
- `numSudokuTry.fxml`: root ahora `TextField` (editable, 1 dígito).
- `numSudokuSolved.fxml`: root ahora `TextArea` con `editable="false"`.

**IMPORTANTE:** al haber cambiado el root de `numSudokuTry.fxml` de `Label` a `TextField`,
el campo `@FXML private Label numSudoku` de `CtrlNumSudokuTry.java` DEBE pasar a `TextField`
o el `FXMLLoader.load()` petará al construir la rejilla.

## Protocolo WebSocket

| Tipo | Dirección | Payload | Significado |
|---|---|---|---|
| `puzzle` | Servidor → Cliente | `{"type":"puzzle","puzzle":"81 chars","solution":"81 chars"}` | Al conectar: el cliente pinta la rejilla (0 = celda libre) |
| `cell` | Cliente → Servidor | `{"type":"cell","index":N,"value":D}` | El usuario teclea un dígito en la celda N |
| `cellSolved` | Servidor → TODOS | `{"type":"cellSolved","index":N,"value":D}` | Acierto: todos bloquean la celda N y muestran D |
| `cellError` | Servidor → emisor | `{"type":"cellError","index":N}` | Fallo: el emisor vacía la celda N (queda editable) |

Regla de juego: un dígito incorrecto NO se muestra a nadie y la celda queda en blanco y
editable; solo un acierto rellena y bloquea la celda para siempre (para todos).

## 1. `com/server/CtrlNumSudokuTry.java`

```java
package com.server;

import java.net.URL;
import java.util.ResourceBundle;

import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.TextField;

public class CtrlNumSudokuTry implements Initializable {

    @FXML
    private TextField numSudoku;

    @Override
    public void initialize(URL url, ResourceBundle rb) {
        // Solo admite vacío o un único dígito (bloquea letras y pegar texto inválido)
        numSudoku.setTextFormatter(new TextFormatter<>(c ->
                c.getControlNewText().matches("\\d?") ? c : null));
    }
}
```

## 2. `com/server/CtrlNumSudokuSolved.java`

```java
package com.server;

import javafx.fxml.FXML;
import javafx.scene.control.TextArea;

public class CtrlNumSudokuSolved {

    @FXML
    private TextArea numSudoku;

    public void setNumber(int n) {
        numSudoku.setText(String.valueOf(n));
    }
}
```

## 3. `com/clientFX/CtrlSockets.java`

1. **Borrar el código muerto** (campos `txtId`, `txtField`, `choiceType`, `choiceUser`,
   cuerpo de `initialize()` y `sendMessage()`). Provoca un NPE al cargar el FXML porque
   esos `fx:id` ya no existen en `viewSockets.fxml`.
2. Añadir `@FXML private GridPane sudokuGrid;` (el FXML ya tiene `fx:id="sudokuGrid"`).
3. Guardar las celdas try en un mapa para poder localizarlas por índice (0–80):
   `private final Map<Integer, TextField> tryCells = new HashMap<>();`
4. `receiveMessage(JSONObject)` — nuevos tipos (el resto va a `txtArea` como hasta ahora):
   - `"puzzle"` → `buildGrid(msgObj.getString("puzzle"))`
   - `"cellSolved"` → `lockCell(msgObj.getInt("index"), msgObj.getInt("value"))`
   - `"cellError"` → `clearCell(msgObj.getInt("index"))`
5. `buildGrid(String puzzle)`: bucle 9×9, `index = row*9 + col`:
   - dígito ≠ 0 → cargar `numSudokuSolved.fxml` con `FXMLLoader` (recuerda que ahora el
     FXML tiene `fx:controller`; usa `loader.getController()` para llamar `setNumber(d)`).
   - dígito = 0 → cargar `numSudokuTry.fxml`; guardar el `TextField` en `tryCells` y
     añadir listener:

```java
tf.textProperty().addListener((obs, oldV, newV) -> {
    if (newV.length() == 1) {
        JSONObject cell = new JSONObject();
        cell.put("type", "cell");
        cell.put("index", index);
        cell.put("value", Integer.parseInt(newV));
        if (Main.wsClient != null && Main.wsClient.isOpen()) {
            Main.wsClient.safeSend(cell.toString());
        }
    }
});
```

   - Colocar cada nodo: `sudokuGrid.add(node, col, row);` (ojo: `add(node, column, row)`).
6. `lockCell(int index, int value)`: cargar `numSudokuSolved.fxml`, `setNumber(value)` y
   `sudokuGrid.setChild(row, col, node)` sustituyendo el TextField (o `getChildren().set`
   localizando el nodo previo); quitar la celda de `tryCells`.
7. `clearCell(int index)`: `tryCells.get(index).clear()` → vuelve a quedar editable.
8. Si `receiveMessage` puede llegar ANTES de que la vista esté cargada, guarda el puzzle
   en un campo y repinta cuando exista `sudokuGrid`.

## 4. `com/server/Main.java` (servidor)

1. Cargar el puzzle al arrancar (relativo al directorio de trabajo, donde se ejecuta
   `run.sh`):

```java
private static final String DATA_FILE = "data/sudoku.json";
// en el constructor o main:
JSONArray puzzles = new JSONArray(Files.readString(Path.of(DATA_FILE)));
JSONObject game = puzzles.getJSONObject(0);   // puzzle compartido para todos
// guardar game.getString("puzzle") y game.getString("solution")
```

2. Estado compartido: `private final char[] board = solution.toCharArray();`
   (o un `Set<Integer> solved` con los índices ya resueltos).
3. En `onOpen`: enviar el puzzle al cliente que entra:

```java
sendSafe(conn, msg(T_PUZZLE)
        .put("puzzle", puzzleStr)
        .put("solution", solutionStr)   // opcional: quitar si quieres validar solo en servidor
        .toString());
```

4. Nuevo `case "cell"` en `onMessage`:

```java
case T_CELL -> {
    int index = obj.optInt(K_INDEX, -1);
    int value = obj.optInt(K_VALUE, -1);
    if (index < 0 || index > 80 || Character.isDigit(value + '0') == false) { /* error */ }
    if (board[index] == Character.forDigit(value, 10)) {   // acierto
        // marcar resuelto, broadcast a TODOS (emisor incluido, para que también la bloquee)
        broadcastExcept(conn, msg(T_CELL_SOLVED).put(K_INDEX, index).put(K_VALUE, value).toString());
        sendSafe(conn, msg(T_CELL_SOLVED).put(K_INDEX, index).put(K_VALUE, value).toString());
    } else {
        sendSafe(conn, msg(T_CELL_ERROR).put(K_INDEX, index).toString());
    }
}
```

5. Añadir las claves/tipos nuevos a las constantes (`K_INDEX`, `K_VALUE`, `T_PUZZLE`,
   `T_CELL`, `T_CELL_SOLVED`, `T_CELL_ERROR`).

## 5. Verificación

```bash
mvn clean test-compile          # que compile
./run.sh com.server.Main        # terminal 1: arranca servidor
./run.sh com.clientFX.Main      # terminal 2: arranca cliente
```

Conectar (ViewConfig → Connect), esperar a que salte a ViewSockets y comprobar:
- Los dígitos ≠ 0 del puzzle aparecen ya rellenos y no editables.
- Al teclear el dígito correcto en una celda 0 → se bloquea y se muestra en TODOS los clientes.
- Al teclear uno incorrecto → se vacía solo en tu cliente y sigue editable.

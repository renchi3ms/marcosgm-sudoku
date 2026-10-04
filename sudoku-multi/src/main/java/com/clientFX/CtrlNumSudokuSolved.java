package com.clientFX;

import javafx.fxml.FXML;
import javafx.scene.control.TextArea;

public class CtrlNumSudokuSolved {

    @FXML
    private TextArea numSudoku;


    public void setNumSudoku(String num) {
        this.numSudoku.setText(num);
    }

}

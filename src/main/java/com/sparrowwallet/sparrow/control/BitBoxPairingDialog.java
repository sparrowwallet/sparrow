package com.sparrowwallet.sparrow.control;

import com.sparrowwallet.sparrow.AppServices;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

import static com.sparrowwallet.sparrow.AppServices.*;

public class BitBoxPairingDialog extends Alert {
    private final ButtonType confirmButtonType = new ButtonType("Confirm", ButtonBar.ButtonData.OK_DONE);

    public BitBoxPairingDialog(String code) {
        super(AlertType.INFORMATION);
        initOwner(getActiveWindow());
        setStageIcon(getDialogPane().getScene().getWindow());
        getDialogPane().getStylesheets().add(AppServices.class.getResource("general.css").toExternalForm());
        setTitle("Confirm BitBox02 Pairing");
        setHeaderText(getTitle());
        VBox vBox = new VBox(20);
        vBox.setAlignment(Pos.CENTER);
        vBox.setPadding(new Insets(10, 20, 10, 20));
        Label instructions = new Label("Confirm the following code is shown on the BitBox02.\nAccept it on the device first, then confirm here.");
        Label codeLabel = new Label(code);
        codeLabel.getStyleClass().add("fixed-width");
        vBox.getChildren().addAll(instructions, codeLabel);
        getDialogPane().setContent(vBox);
        moveToActiveWindowScreen(this);
        getDialogPane().getButtonTypes().clear();
        getDialogPane().getButtonTypes().addAll(confirmButtonType, ButtonType.CANCEL);
        getDialogPane().lookupButton(confirmButtonType).setDisable(true);
    }

    public void setDeviceConfirmed() {
        getDialogPane().lookupButton(confirmButtonType).setDisable(false);
    }

    public boolean isConfirmed() {
        return getResult() == confirmButtonType;
    }
}

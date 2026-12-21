package com.sparrowwallet.sparrow.terminal;

import com.googlecode.lanterna.gui2.dialogs.MessageDialogBuilder;
import com.googlecode.lanterna.gui2.dialogs.MessageDialogButton;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.sparrow.InteractionServices;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;

import java.text.BreakIterator;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

public class TerminalInteractionServices implements InteractionServices {
    private final Object passphraseShowing = new Object();

    @Override
    @SuppressWarnings("unchecked")
    public Optional<ButtonType> showAlert(String title, String content, Alert.AlertType alertType, Node graphic, ButtonType... buttons) {
        if(Platform.isFxApplicationThread()) {
            //Another alert may be raised before this one is answered, and each needs an event loop of its own to return the answer it was given
            Object alertShowing = new Object();
            SparrowTerminal.get().getGuiThread().invokeLater(() -> {
                Optional<ButtonType> optButtonType = showMessageDialog(title, content, buttons);
                Platform.runLater(() -> Platform.exitNestedEventLoop(alertShowing, optButtonType));
            });
            return (Optional<ButtonType>)Platform.enterNestedEventLoop(alertShowing);
        } else {
            return showMessageDialog(title, content, buttons);
        }
    }

    private Optional<ButtonType> showMessageDialog(String title, String content, ButtonType[] buttons) {
        String formattedContent = formatLines(content, 50);

        //A button carrying text of its own cannot be shown by MessageDialog, and is the only description of what it does, so those alerts get a
        //dialog built from the supplied buttons directly. Keeping MessageDialog for the rest also keeps getButton injective over the buttons it maps
        if(Arrays.stream(buttons).anyMatch(TerminalInteractionServices::isCustomButton)) {
            return Optional.ofNullable(new ButtonTypeDialog(title, formattedContent, buttons).showDialog(SparrowTerminal.get().getGui()));
        }

        MessageDialogBuilder builder = new MessageDialogBuilder().setTitle(title).setText("\n" + formattedContent);
        for(ButtonType buttonType : buttons) {
            builder.addButton(getButton(buttonType));
        }

        MessageDialogButton button = builder.build().showDialog(SparrowTerminal.get().getGui());
        return Arrays.stream(buttons).filter(buttonType -> button.equals(getButton(buttonType))).findFirst();
    }

    private static boolean isCustomButton(ButtonType buttonType) {
        return !ButtonType.OK.equals(buttonType) && !ButtonType.CANCEL.equals(buttonType) && !ButtonType.YES.equals(buttonType)
                && !ButtonType.NO.equals(buttonType) && !ButtonType.CLOSE.equals(buttonType);
    }

    static String formatLines(String input, int maxLength) {
        StringBuilder builder = new StringBuilder();
        BreakIterator boundary = BreakIterator.getLineInstance(Locale.ROOT);
        boundary.setText(input);
        int start = boundary.first();
        int end = boundary.next();
        int lineLength = 0;

        while(end != BreakIterator.DONE) {
            String word = input.substring(start,end);
            //A line break in the text ends the line, so only what comes before it counts towards this line and only what follows towards the next
            int lineBreak = word.lastIndexOf('\n');
            int wordLength = lineBreak < 0 ? word.length() : lineBreak;
            lineLength = lineLength + wordLength;
            if (lineLength >= maxLength) {
                builder.append("\n");
                lineLength = wordLength;
            }
            builder.append(word);
            if(lineBreak >= 0) {
                lineLength = word.length() - lineBreak - 1;
            }
            start = end;
            end = boundary.next();
        }

        return builder.toString();
    }

    private MessageDialogButton getButton(ButtonType buttonType) {
        if(ButtonType.OK.equals(buttonType)) {
            return MessageDialogButton.OK;
        }
        if(ButtonType.CANCEL.equals(buttonType)) {
            return MessageDialogButton.Cancel;
        }
        if(ButtonType.YES.equals(buttonType)) {
            return MessageDialogButton.Yes;
        }
        if(ButtonType.NO.equals(buttonType)) {
            return MessageDialogButton.No;
        }
        if(ButtonType.CLOSE.equals(buttonType)) {
            return MessageDialogButton.Close;
        }

        throw new IllegalArgumentException("Cannot find button for " + buttonType);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Optional<String> requestPassphrase(String walletName, Keystore keystore) {
        if(Platform.isFxApplicationThread()) {
            SparrowTerminal.get().getGuiThread().invokeLater(() -> {
                Optional<String> optPassphrase = showPassphraseDialog(walletName, keystore);
                Platform.runLater(() -> Platform.exitNestedEventLoop(passphraseShowing, optPassphrase));
            });
            return (Optional<String>)Platform.enterNestedEventLoop(passphraseShowing);
        } else {
            return showPassphraseDialog(walletName, keystore);
        }
    }

    private Optional<String> showPassphraseDialog(String walletName, Keystore keystore) {
        PassphraseDialog passphraseDialog = new PassphraseDialog(walletName, keystore);
        String passphrase = passphraseDialog.showDialog(SparrowTerminal.get().getGui());
        return passphrase == null ? Optional.empty() : Optional.of(passphrase);
    }
}

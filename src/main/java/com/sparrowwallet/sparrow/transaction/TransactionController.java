package com.sparrowwallet.sparrow.transaction;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.protocol.*;
import com.sparrowwallet.drongo.psbt.PSBT;
import com.sparrowwallet.drongo.psbt.PSBTInput;
import com.sparrowwallet.drongo.psbt.PSBTOutput;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.TransactionTabData;
import com.sparrowwallet.sparrow.control.TransactionHexArea;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.net.ElectrumServer;
import javafx.application.Platform;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.AccessibleAttribute;
import javafx.scene.AccessibleRole;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.Pane;
import org.controlsfx.control.MasterDetailPane;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URL;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class TransactionController implements Initializable {
    private static final Logger log = LoggerFactory.getLogger(TransactionController.class);
    private static final DataFormat JAVA_FORMAT = new DataFormat("application/x-java-serialized-object");

    @FXML
    private Node tabContent;

    @FXML
    private MasterDetailPane transactionMasterDetail;

    @FXML
    private SplitPane txSplitPane;

    @FXML
    private TreeView<TransactionForm> txtree;

    @FXML
    private Pane txpane;

    @FXML
    private TransactionHexArea txhex;

    private TransactionData txdata;

    private TransactionView initialView;
    private Integer initialIndex;

    private int selectedInputIndex = -1;
    private int selectedOutputIndex = -1;

    private boolean allInputsFetchedFromWallet;
    private boolean transactionsFetched;

    private TreeItem<TransactionForm> draggedItem;
    private TreeCell<TransactionForm> dropZone;

    private final DoubleProperty txTreeWidthProperty = new SimpleDoubleProperty();

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        EventManager.get().register(this);
    }

    public void initializeView() {
        fetchTransactions();
        initializeTxTree();
        transactionMasterDetail.setDividerPosition(0.85);
        transactionMasterDetail.setShowDetailNode(Config.get().isShowTransactionHex());
        txhex.setTransaction(getTransaction());
        highlightTxHex();

        transactionMasterDetail.sceneProperty().addListener((observable, oldScene, newScene) -> {
            if(oldScene == null && newScene != null) {
                transactionMasterDetail.setDividerPosition(AppServices.isReducedWindowHeight(transactionMasterDetail) ? 0.9 : 0.85);
            }
        });
    }

    private void fetchTransactions() {
        fetchThisAndInputBlockTransactions(0, Math.min(getTransaction().getInputs().size(), PageForm.PAGE_SIZE));
        fetchOutputBlockTransactions(0, Math.min(getTransaction().getOutputs().size(), PageForm.PAGE_SIZE));

        if(TransactionView.INPUT.equals(initialView) && initialIndex >= PageForm.PAGE_SIZE) {
            fetchThisAndInputBlockTransactions(initialIndex, initialIndex + 1);
        } else if(TransactionView.OUTPUT.equals(initialView) && initialIndex >= PageForm.PAGE_SIZE) {
            fetchOutputBlockTransactions(initialIndex, initialIndex + 1);
        }
    }

    private void initializeTxTree() {
        txTreeWidthProperty.bind(txSplitPane.widthProperty().multiply(txSplitPane.getDividers().getFirst().positionProperty()));
        txtree.minWidthProperty().addListener((_, oldWidth, newWidth) -> {
            if(newWidth.doubleValue() < oldWidth.doubleValue() && txSplitPane.getWidth() > 0 && txtree.getWidth() <= oldWidth.doubleValue() + 1) {
                Platform.runLater(() -> txSplitPane.setDividerPosition(0, newWidth.doubleValue() / txSplitPane.getWidth()));
            }
        });

        HeadersForm headersForm = new HeadersForm(txdata);
        TreeItem<TransactionForm> rootItem = new TreeItem<>(headersForm);
        rootItem.setExpanded(true);

        InputsForm inputsForm = new InputsForm(txdata);
        TreeItem<TransactionForm> inputsItem = new TreeItem<>(inputsForm);
        inputsItem.setExpanded(true);
        boolean inputPagingAdded = false;
        for(int i = 0; i < getTransaction().getInputs().size(); i++) {
            if(allInputsFetchedFromWallet || i < PageForm.PAGE_SIZE) {
                TreeItem<TransactionForm> inputItem = createInputTreeItem(i);
                inputsItem.getChildren().add(inputItem);
            } else if(TransactionView.INPUT.equals(initialView) && i == initialIndex) {
                TreeItem<TransactionForm> inputItem = createInputTreeItem(i);
                inputsItem.getChildren().add(inputItem);
                inputPagingAdded = false;
            } else if(!inputPagingAdded) {
                PageForm pageForm = new PageForm(TransactionView.INPUT, i, Math.min(getTransaction().getInputs().size(), i + PageForm.PAGE_SIZE));
                TreeItem<TransactionForm> pageItem = new TreeItem<>(pageForm);
                inputsItem.getChildren().add(pageItem);
                inputPagingAdded = true;
            }
        }

        OutputsForm outputsForm = new OutputsForm(txdata);
        TreeItem<TransactionForm> outputsItem = new TreeItem<>(outputsForm);
        outputsItem.setExpanded(true);
        boolean outputPagingAdded = false;
        for(int i = 0; i < getTransaction().getOutputs().size(); i++) {
            if(getPSBT() != null || i < PageForm.PAGE_SIZE) {
                TreeItem<TransactionForm> outputItem = createOutputTreeItem(i);
                outputsItem.getChildren().add(outputItem);
            } else if(TransactionView.OUTPUT.equals(initialView) && i == initialIndex) {
                TreeItem<TransactionForm> outputItem = createOutputTreeItem(i);
                outputsItem.getChildren().add(outputItem);
                outputPagingAdded = false;
            } else if(!outputPagingAdded) {
                PageForm pageForm = new PageForm(TransactionView.OUTPUT, i, Math.min(getTransaction().getOutputs().size(), i + PageForm.PAGE_SIZE));
                TreeItem<TransactionForm> pageItem = new TreeItem<>(pageForm);
                outputsItem.getChildren().add(pageItem);
                outputPagingAdded = true;
            }
        }

        rootItem.getChildren().add(inputsItem);
        rootItem.getChildren().add(outputsItem);
        txtree.setRoot(rootItem);

        txtree.setCellFactory(tc -> new TreeCell<>() {
            @Override
            protected void updateItem(TransactionForm form, boolean empty) {
                super.updateItem(form, empty);

                setText(null);
                setGraphic(null);
                setTooltip(null);
                setContextMenu(null);

                if(form != null) {
                    Label label = form.getLabel();
                    label.maxWidthProperty().bind(txTreeWidthProperty.subtract(62));
                    setGraphic(label);

                    Address address = null;
                    if(form instanceof IndexedTransactionForm indexedForm) {
                        address = indexedForm.getAddress();
                    }

                    if(address != null) {
                        Tooltip tooltip = new Tooltip(label.getText() + (label.getText().equals(address.toString()) ? "" : "\n" + address));
                        tooltip.setMaxWidth(transactionMasterDetail.getWidth());
                        tooltip.setWrapText(true);
                        label.setTooltip(tooltip);
                    }

                    if(form.getSigningWallet() == null && form.isEditable()) {
                        setOnDragDetected(event -> dragDetected(event, this));
                        setOnDragOver(event -> dragOver(event, this));
                        setOnDragDropped(event -> drop(event, this));
                    } else {
                        setOnDragDetected(null);
                        setOnDragOver(null);
                        setOnDragDropped(null);
                    }
                }
            }

            @Override
            public Object queryAccessibleAttribute(AccessibleAttribute attribute, Object... parameters) {
                //Empty cells fill the space below the tree and have nothing to read
                if(isEmpty()) {
                    if(attribute == AccessibleAttribute.ROLE) {
                        return AccessibleRole.NODE;
                    } else if(attribute == AccessibleAttribute.CHILDREN) {
                        return FXCollections.emptyObservableList();
                    }
                }

                return super.queryAccessibleAttribute(attribute, parameters);
            }
        });

        txdata.signingWalletProperty().addListener((observable, oldValue, newValue) -> {
            txtree.refresh();
        });

        txdata.walletTransactionProperty().addListener((observable, oldValue, newValue) -> {
            txtree.refresh();
        });

        txtree.getSelectionModel().selectedItemProperty().addListener((observable, old_val, selectedItem) -> {
            TransactionForm transactionForm = selectedItem.getValue();
            if(transactionForm instanceof PageForm) {
                PageForm pageForm = (PageForm)transactionForm;
                Optional<TreeItem<TransactionForm>> optParentItem = txtree.getRoot().getChildren().stream()
                        .filter(item -> item.getValue().getView().equals(pageForm.getView().equals(TransactionView.INPUT) ? TransactionView.INPUTS : TransactionView.OUTPUTS)).findFirst();

                if(optParentItem.isPresent()) {
                    TreeItem<TransactionForm> parentItem = optParentItem.get();
                    int treeIndex = parentItem.getChildren().indexOf(selectedItem);
                    parentItem.getChildren().remove(selectedItem);

                    int max = pageForm.getView().equals(TransactionView.INPUT) ? getTransaction().getInputs().size() : getTransaction().getOutputs().size();
                    for(int i = pageForm.getPageStart(); i < max && i < pageForm.getPageEnd(); i++) {
                        int txIndex = i;
                        TreeItem<TransactionForm> newItem = pageForm.getView().equals(TransactionView.INPUT) ? createInputTreeItem(txIndex) : createOutputTreeItem(txIndex);
                        Optional<TreeItem<TransactionForm>> optionalExisting = parentItem.getChildren().stream().filter(item -> ((IndexedTransactionForm)item.getValue()).getIndex() == txIndex).findFirst();

                        boolean pageItem = false;
                        if(optionalExisting.isPresent() && optionalExisting.get().getValue() instanceof PageForm) {
                            parentItem.getChildren().remove(optionalExisting.get());
                            pageItem = true;
                        }

                        if(optionalExisting.isEmpty() || pageItem) {
                            if(treeIndex >= parentItem.getChildren().size()) {
                                parentItem.getChildren().add(newItem);
                            } else {
                                parentItem.getChildren().add(treeIndex, newItem);
                            }
                        }

                        treeIndex++;
                    }

                    if(pageForm.getPageEnd() < max) {
                        PageForm nextPageForm = new PageForm(pageForm.getView(), pageForm.getPageEnd(), Math.min(max, pageForm.getPageEnd() + PageForm.PAGE_SIZE));
                        TreeItem<TransactionForm> nextPageItem = new TreeItem<>(nextPageForm);
                        if(pageForm.getPageEnd() >= parentItem.getChildren().size()) {
                            parentItem.getChildren().add(nextPageItem);
                        } else {
                            parentItem.getChildren().add(pageForm.getPageEnd(), nextPageItem);
                        }
                    }

                    if(pageForm.getView().equals(TransactionView.INPUT)) {
                        fetchThisAndInputBlockTransactions(pageForm.getPageStart(), Math.min(max, pageForm.getPageEnd()));
                    } else {
                        fetchOutputBlockTransactions(pageForm.getPageStart(), Math.min(max, pageForm.getPageEnd()));
                    }

                    setTreeSelection(pageForm.getView(), pageForm.getPageStart());
                }
            } else {
                Node detailPane = null;
                for(Node txdetail : txpane.getChildren()) {
                    TransactionForm childForm = (TransactionForm)txdetail.getUserData();
                    if(transactionForm == childForm) {
                        detailPane = txdetail;
                        txdetail.setViewOrder(0);
                        txdetail.setVisible(true);
                    } else {
                        txdetail.setViewOrder(1);
                        txdetail.setVisible(false);
                    }
                }

                try {
                    if(detailPane == null) {
                        detailPane = transactionForm.getContents();
                        detailPane.setViewOrder(0);
                        txpane.getChildren().add(detailPane);
                    }
                } catch (IOException e) {
                    throw new IllegalStateException("Can't find pane", e);
                }

                if(detailPane instanceof Parent) {
                    Parent parent = (Parent)detailPane;
                    txhex.getStylesheets().clear();
                    txhex.getStylesheets().addAll(parent.getStylesheets());

                    selectedInputIndex = -1;
                    selectedOutputIndex = -1;
                    if(transactionForm instanceof InputForm) {
                        InputForm inputForm = (InputForm) transactionForm;
                        selectedInputIndex = inputForm.getTransactionInput().getIndex();
                    } else if(transactionForm instanceof OutputForm) {
                        OutputForm outputForm = (OutputForm) transactionForm;
                        selectedOutputIndex = outputForm.getTransactionOutput().getIndex();
                    }

                    Platform.runLater(this::highlightTxHex);
                }
            }
        });

        if(initialView != null) {
            Platform.runLater(() -> setTreeSelection(initialView, initialIndex));
        } else {
            txtree.getSelectionModel().select(txtree.getRoot());
        }
    }

    private TreeItem<TransactionForm> createInputTreeItem(int inputIndex) {
        TransactionInput txInput = getTransaction().getInputs().get(inputIndex);
        PSBTInput psbtInput = null;
        if(getPSBT() != null && getPSBT().getPsbtInputs().size() > txInput.getIndex()) {
            psbtInput = getPSBT().getPsbtInputs().get(txInput.getIndex());
        }
        InputForm inputForm = (getPSBT() != null ? new InputForm(txdata, psbtInput) : new InputForm(txdata, txInput));
        return new TreeItem<>(inputForm);
    }

    private TreeItem<TransactionForm> createOutputTreeItem(int outputIndex) {
        TransactionOutput txOutput = getTransaction().getOutputs().get(outputIndex);
        PSBTOutput psbtOutput = null;
        if (getPSBT() != null && getPSBT().getPsbtOutputs().size() > txOutput.getIndex()) {
            psbtOutput = getPSBT().getPsbtOutputs().get(txOutput.getIndex());
        }
        OutputForm outputForm = (getPSBT() != null ? new OutputForm(txdata, psbtOutput) : new OutputForm(txdata, txOutput));
        return new TreeItem<>(outputForm);
    }

    public void setTreeSelection(TransactionView view, Integer index) {
        TreeItem<TransactionForm> treeItem = getTreeItem(view, index);
        txtree.getSelectionModel().select(treeItem);
        txtree.scrollTo(txtree.getRow(treeItem));
    }

    private TreeItem<TransactionForm> getTreeItem(TransactionView view, Integer index) {
        return getTreeItem(txtree.getRoot(), view, index);
    }

    private TreeItem<TransactionForm> getTreeItem(TreeItem<TransactionForm> treeItem, TransactionView view, Integer index) {
        if(treeItem.getValue().getView().equals(view)) {
            if(view.equals(TransactionView.INPUT) || view.equals(TransactionView.OUTPUT)) {
                IndexedTransactionForm txForm = (IndexedTransactionForm)treeItem.getValue();
                if(txForm.getIndex() == index) {
                    return treeItem;
                }
            } else {
                return treeItem;
            }
        }

        for(TreeItem<TransactionForm> childItem : treeItem.getChildren()) {
            TreeItem<TransactionForm> foundItem = getTreeItem(childItem, view, index);
            if(foundItem != null) {
                return foundItem;
            }
        }

        return null;
    }

    void highlightTxHex() {
        txhex.applyHighlighting(getTransaction(), selectedInputIndex, selectedOutputIndex);
        setTxHexHideAmounts(Config.get().isHideAmounts());
    }

    private void setTxHexHideAmounts(boolean hideAmounts) {
        if(hideAmounts) {
            if(!txhex.getStyleClass().contains("hide-amounts")) {
                txhex.getStyleClass().add("hide-amounts");
            }
        } else {
            txhex.getStyleClass().remove("hide-amounts");
        }
    }

    private void fetchThisAndInputBlockTransactions(int indexStart, int indexEnd) {
        BlockTransaction blockTx = null;
        Set<Sha256Hash> inputReferences = getTransaction().getInputs().stream().map(input -> input.getOutpoint().getHash()).collect(Collectors.toSet());
        Map<Sha256Hash, BlockTransaction> inputTransactions = new HashMap<>();

        for(Wallet wallet : AppServices.get().getOpenWallets().keySet()) {
            if(blockTx == null && wallet.getWalletTransaction(getTransaction().getTxId()) != null) {
                blockTx = wallet.getWalletTransaction(getTransaction().getTxId());
            }
            for(Iterator<Sha256Hash> iter = inputReferences.iterator(); iter.hasNext(); ) {
                Sha256Hash inputReference = iter.next();
                if(inputTransactions.get(inputReference) == null && wallet.getWalletTransaction(inputReference) != null) {
                    inputTransactions.put(inputReference, wallet.getWalletTransaction(inputReference));
                    iter.remove();
                }
            }
        }

        final BlockTransaction walletBlockTx = blockTx;
        if(inputReferences.isEmpty() && (getPSBT() != null || blockTx != null)) {
            allInputsFetchedFromWallet = true;
            transactionsFetched = true;
            Platform.runLater(() -> EventManager.get().post(new BlockTransactionFetchedEvent(getTransaction(), walletBlockTx, inputTransactions, 0, getTransaction().getInputs().size())));
        } else if(!AppServices.isConnected()) {
            Platform.runLater(() -> EventManager.get().post(new BlockTransactionFetchedEvent(getTransaction(), walletBlockTx, Collections.emptyMap(), 0, getTransaction().getInputs().size())));
        } else if(AppServices.isConnected() && indexStart < getTransaction().getInputs().size()) {
            Set<Sha256Hash> references = new HashSet<>();
            //Asked for with the first page alone, since a later page cannot learn anything about it that the first did not, and would replace what has
            //been proven since with the server's unproven word. A confirmed wallet transaction is not asked for at all, being proven at its height already
            if(getPSBT() == null && indexStart == 0 && (walletBlockTx == null || walletBlockTx.getHeight() <= 0)) {
                references.add(getTransaction().getTxId());
            }

            int maxIndex = Math.min(getTransaction().getInputs().size(), indexEnd);
            for(int i = indexStart; i < maxIndex; i++) {
                TransactionInput input = getTransaction().getInputs().get(i);
                if(!input.isCoinBase()) {
                    references.add(input.getOutpoint().getHash());
                }
            }

            if(references.isEmpty()) {
                //A coinbase transaction the wallet already holds proven: there is no input to fetch and no reason to ask about the transaction itself,
                //but the form is still waiting to be told what the wallet has
                transactionsFetched = true;
                Platform.runLater(() -> EventManager.get().post(new BlockTransactionFetchedEvent(getTransaction(), walletBlockTx, Collections.emptyMap(), indexStart, maxIndex)));
                return;
            }

            ElectrumServer.TransactionReferenceService transactionReferenceService = new ElectrumServer.TransactionReferenceService(references);
            transactionReferenceService.setOnSucceeded(successEvent -> {
                //The first page is the one that asks about the transaction itself, so only it settles whether a reconnect need fetch again: a later
                //page succeeding says nothing about a first page that failed, and would otherwise stand in for it
                if(indexStart == 0) {
                    transactionsFetched = true;
                }
                Map<Sha256Hash, BlockTransaction> transactionMap = transactionReferenceService.getValue();
                //Only the page that asks about the transaction reports it, since a page that did not ask has nothing of its own to say and would
                //otherwise answer with what the wallet holds over what the first page was told
                BlockTransaction thisBlockTx = indexStart == 0 ? walletBlockTx : null;
                Map<Sha256Hash, BlockTransaction> retrievedInputTransactions = new HashMap<>();
                for(Sha256Hash txid : transactionMap.keySet()) {
                    BlockTransaction retrievedBlockTx = transactionMap.get(txid);
                    if(txid.equals(getTransaction().getTxId())) {
                        thisBlockTx = retrievedBlockTx;
                    } else {
                        retrievedInputTransactions.put(txid, retrievedBlockTx);
                        references.remove(txid);
                    }
                }

                references.remove(getTransaction().getTxId());
                final BlockTransaction finalBlockTx = thisBlockTx;
                if(!references.isEmpty()) {
                    //Post what was retrieved over an empty range, since the inputs that are missing have not been fetched
                    log.warn("Failed to retrieve all referenced input transactions");
                    Platform.runLater(() -> {
                        EventManager.get().post(new BlockTransactionFetchedEvent(getTransaction(), finalBlockTx, retrievedInputTransactions, indexStart, indexStart));
                    });
                    return;
                }

                Platform.runLater(() -> {
                    EventManager.get().post(new BlockTransactionFetchedEvent(getTransaction(), finalBlockTx, retrievedInputTransactions, indexStart, maxIndex));
                });
            });
            transactionReferenceService.setOnFailed(failedEvent -> {
                log.error("Error fetching transaction or input references", failedEvent.getSource().getException());
                if(references.contains(getTransaction().getTxId())) {
                    EventManager.get().post(new TransactionFetchFailedEvent(getTransaction(), failedEvent.getSource().getException(), indexStart, maxIndex));
                } else {
                    EventManager.get().post(new TransactionReferencesFailedEvent(getTransaction(), failedEvent.getSource().getException(), indexStart, maxIndex));
                }
            });
            EventManager.get().post(new TransactionReferencesStartedEvent(getTransaction(), indexStart, maxIndex));
            transactionReferenceService.start();
        }
    }

    private void fetchOutputBlockTransactions(int indexStart, int indexEnd) {
        if(AppServices.isConnected() && getPSBT() == null && indexStart < getTransaction().getOutputs().size()) {
            int maxIndex = Math.min(getTransaction().getOutputs().size(), indexEnd);

            Map<Sha256Hash, BlockTransaction> transactionMap = new HashMap<>();
            List<Set<BlockTransactionHash>> blockTransactionHashes = new ArrayList<>(getTransaction().getOutputs().size());
            for(int i = 0; i < getTransaction().getOutputs().size(); i++) {
                blockTransactionHashes.add(null);
            }

            Map<Script, WalletNode> openWalletOutputScripts = new HashMap<>();
            for(Wallet wallet : AppServices.get().getOpenWallets().keySet().stream().filter(Wallet::isValid).collect(Collectors.toList())) {
                openWalletOutputScripts.putAll(wallet.getWalletOutputScripts());
            }

            for(int i = indexStart; i < getTransaction().getOutputs().size() && i < maxIndex; i++) {
                TransactionOutput output = getTransaction().getOutputs().get(i);
                long outputIndex = i;
                List<ScriptChunk> chunks = output.getScript().getChunks();
                WalletNode walletNode = openWalletOutputScripts.get(output.getScript());
                //A wallet which has not yet seen this output cannot say whether it is spent, so it answers only for an output it holds and the server is asked otherwise
                if(!chunks.isEmpty() && chunks.get(0).isOpCode() && chunks.get(0).getOpcode() == ScriptOpCodes.OP_RETURN) {
                    blockTransactionHashes.set(i, Collections.emptySet());
                } else if(walletNode != null && walletNode.getTransactionOutputs().stream()
                        .anyMatch(txo -> txo.getHash().equals(getTransaction().getTxId()) && txo.getIndex() == outputIndex)) {
                    Set<BlockTransactionHash> references = walletNode.getTransactionOutputs().stream().flatMap(txo -> txo.isSpent() ? Stream.of(txo.getSpentBy()) : Stream.empty()).collect(Collectors.toCollection(TreeSet::new));
                    blockTransactionHashes.set(i, references);
                    for(BlockTransactionHash reference : references) {
                        BlockTransaction blkTx = walletNode.getWallet().getWalletTransaction(reference.getHash());
                        if(blkTx != null) {
                            transactionMap.put(reference.getHash(), blkTx);
                        }
                    }
                }
            }

            ElectrumServer.TransactionOutputsReferenceService transactionOutputsReferenceService = new ElectrumServer.TransactionOutputsReferenceService(getTransaction(), indexStart, maxIndex, blockTransactionHashes, transactionMap);
            transactionOutputsReferenceService.setOnSucceeded(successEvent -> {
                List<BlockTransaction> outputTransactions = transactionOutputsReferenceService.getValue();
                Platform.runLater(() -> {
                    EventManager.get().post(new BlockTransactionOutputsFetchedEvent(getTransaction(), outputTransactions, indexStart, maxIndex));
                });
            });
            transactionOutputsReferenceService.setOnFailed(failedEvent -> {
                log.error("Error fetching transaction output references", failedEvent.getSource().getException());
                EventManager.get().post(new TransactionReferencesFailedEvent(getTransaction(), failedEvent.getSource().getException(), indexStart, maxIndex));
            });
            EventManager.get().post(new TransactionReferencesStartedEvent(getTransaction(), indexStart, maxIndex));
            transactionOutputsReferenceService.start();
        }
    }

    public void setTransactionData(TransactionData transactionData) {
        this.txdata = transactionData;
    }

    public Transaction getTransaction() {
        return txdata.getTransaction();
    }

    public PSBT getPSBT() {
        return txdata.getPsbt();
    }

    public BlockTransaction getBlockTransaction() {
        return txdata.getBlockTransaction();
    }

    public void setInitialView(TransactionView initialView, Integer initialIndex) {
        this.initialView = initialView;
        this.initialIndex = initialIndex;
    }

    private void dragDetected(MouseEvent event, TreeCell<TransactionForm> treeCell) {
        draggedItem = treeCell.getTreeItem();

        if(!draggedItem.getChildren().isEmpty()) {
            return;
        }
        Dragboard db = treeCell.startDragAndDrop(TransferMode.MOVE);

        ClipboardContent content = new ClipboardContent();
        content.put(JAVA_FORMAT, draggedItem.getValue().toString());
        db.setContent(content);
        db.setDragView(treeCell.snapshot(null, null));
        event.consume();
    }

    private void dragOver(DragEvent event, TreeCell<TransactionForm> treeCell) {
        if(!event.getDragboard().hasContent(JAVA_FORMAT)) {
            return;
        }
        TreeItem<TransactionForm> thisItem = treeCell.getTreeItem();

        if(draggedItem == null || thisItem == null || thisItem == draggedItem) {
            return;
        }
        if(draggedItem.getParent() == null || thisItem.getParent() == null) {
            return;
        }
        if(draggedItem.getValue() instanceof InputForm && (thisItem.getValue() instanceof OutputForm || thisItem.getValue() instanceof OutputsForm)) {
            return;
        }
        if(draggedItem.getValue() instanceof OutputForm && (thisItem.getValue() instanceof InputForm || thisItem.getValue() instanceof InputsForm)) {
            return;
        }

        event.acceptTransferModes(TransferMode.MOVE);
        if(!Objects.equals(dropZone, treeCell)) {
            this.dropZone = treeCell;
        }
    }

    private void drop(DragEvent event, TreeCell<TransactionForm> treeCell) {
        Dragboard db = event.getDragboard();
        if(!db.hasContent(JAVA_FORMAT)) {
            return;
        }

        TreeItem<TransactionForm> thisItem = treeCell.getTreeItem();
        TreeItem<TransactionForm> droppedItemParent = draggedItem.getParent();

        int fromIndex = droppedItemParent.getChildren().indexOf(draggedItem);
        int toIndex = Objects.equals(droppedItemParent, thisItem) ? 0 : thisItem.getParent().getChildren().indexOf(thisItem);
        droppedItemParent.getChildren().remove(draggedItem);

        if(Objects.equals(droppedItemParent, thisItem)) {
            thisItem.getChildren().add(toIndex, draggedItem);
        } else {
            thisItem.getParent().getChildren().add(toIndex, draggedItem);
        }

        PSBT psbt = getPSBT();
        //A PSBTv0 provides the transaction shown, so moving an item in the PSBT has already moved it there
        boolean sharedTransaction = psbt.getTransaction() == getTransaction();
        if(draggedItem.getValue() instanceof InputForm) {
            psbt.moveInput(fromIndex, toIndex);
            if(!sharedTransaction) {
                getTransaction().moveInput(fromIndex, toIndex);
            }
        } else if(draggedItem.getValue() instanceof OutputForm) {
            psbt.moveOutput(fromIndex, toIndex);
            if(!sharedTransaction) {
                getTransaction().moveOutput(fromIndex, toIndex);
            }
        }

        for(int i = 0; i < draggedItem.getParent().getChildren().size(); i++) {
            if(draggedItem.getParent().getChildren().get(i).getValue() instanceof IndexedTransactionForm indexedTransactionForm) {
                indexedTransactionForm.setIndex(i);
            }
        }

        txtree.getSelectionModel().select(draggedItem);
        event.setDropCompleted(true);

        EventManager.get().post(new PSBTReorderedEvent(psbt));
    }

    @Subscribe
    public void viewTransaction(ViewTransactionEvent event) {
        if(txdata.getTransaction().getTxId().equals(event.getTransaction().getTxId())) {
            TreeItem<TransactionForm> existingItem = getTreeItem(event.getInitialView(), event.getInitialIndex());
            if(existingItem != null && !(existingItem.getValue() instanceof PageForm)) {
                setTreeSelection(event.getInitialView(), event.getInitialIndex());
            } else if(event.getInitialView().equals(TransactionView.INPUT) || event.getInitialView().equals(TransactionView.OUTPUT)) {
                TreeItem<TransactionForm> parentItem = getTreeItem(event.getInitialView().equals(TransactionView.INPUT) ? TransactionView.INPUTS : TransactionView.OUTPUTS, null);
                TreeItem<TransactionForm> newItem = event.getInitialView().equals(TransactionView.INPUT) ? createInputTreeItem(event.getInitialIndex()) : createOutputTreeItem(event.getInitialIndex());

                int max = event.getInitialView().equals(TransactionView.INPUT) ? getTransaction().getInputs().size() : getTransaction().getOutputs().size();
                PageForm nextPageForm = new PageForm(event.getInitialView(), event.getInitialIndex() + 1, Math.min(max, event.getInitialIndex() + 1 + PageForm.PAGE_SIZE));
                TreeItem<TransactionForm> nextPageItem = new TreeItem<>(nextPageForm);

                if(existingItem != null) {
                    parentItem.getChildren().remove(existingItem);
                }

                int highestIndex = ((IndexedTransactionForm)parentItem.getChildren().get(parentItem.getChildren().size() - 1).getValue()).getIndex();
                if(event.getInitialIndex() < highestIndex) {
                    for(int i = 0; i < parentItem.getChildren().size(); i++) {
                        TreeItem<TransactionForm> childItem = parentItem.getChildren().get(i);
                        IndexedTransactionForm txForm = (IndexedTransactionForm)childItem.getValue();
                        if(txForm.getIndex() > event.getInitialIndex()) {
                            parentItem.getChildren().add(i, newItem);
                            if(txForm.getIndex() != event.getInitialIndex() + 1) {
                                parentItem.getChildren().add(i + 1, nextPageItem);
                            }
                            break;
                        }
                    }
                } else {
                    parentItem.getChildren().add(newItem);
                    if((event.getInitialIndex() + 1) != max) {
                        parentItem.getChildren().add(nextPageItem);
                    }
                }

                if(event.getInitialView().equals(TransactionView.INPUT)) {
                    fetchThisAndInputBlockTransactions(event.getInitialIndex(), event.getInitialIndex() + 1);
                } else {
                    fetchOutputBlockTransactions(event.getInitialIndex(), event.getInitialIndex() + 1);
                }

                setTreeSelection(event.getInitialView(), event.getInitialIndex());
            }
        }
    }

    @Subscribe
    public void transactionChanged(TransactionChangedEvent event) {
        if(event.getTransaction().equals(getTransaction())) {
            txhex.setTransaction(getTransaction());
            highlightTxHex();
            txtree.refresh();
        }
    }

    @Subscribe
    public void tabSelected(TransactionTabSelectedEvent event) {

    }

    @Subscribe
    public void tabChanged(TransactionTabChangedEvent event) {
        transactionMasterDetail.setShowDetailNode(event.isTxHexVisible());
    }

    @Subscribe
    public void blockTransactionFetched(BlockTransactionFetchedEvent event) {
        if(event.getTxId().equals(getTransaction().getTxId()) && !event.getInputTransactions().isEmpty()) {
            if(event.getBlockTransaction() != null && (!Sha256Hash.ZERO_HASH.equals(event.getBlockTransaction().getBlockHash()) || txdata.getBlockTransaction() == null)) {
                txdata.setBlockTransaction(event.getBlockTransaction());
            }
            if(txdata.getInputTransactions() == null) {
                txdata.setInputTransactions(event.getInputTransactions());
            } else {
                txdata.getInputTransactions().putAll(event.getInputTransactions());
            }
            txdata.updateInputsFetchedRange(event.getPageStart(), event.getPageEnd());
        }
    }

    @Subscribe
    public void blockTransactionOutputsFetched(BlockTransactionOutputsFetchedEvent event) {
        if (event.getTxId().equals(getTransaction().getTxId())) {
            if(txdata.getOutputTransactions() == null) {
                txdata.setOutputTransactions(event.getOutputTransactions());
            } else {
                for(int i = event.getPageStart(); i < event.getPageEnd(); i++) {
                    txdata.getOutputTransactions().set(i, event.getOutputTransactions().get(i));
                }
            }
            txdata.updateOutputsFetchedRange(event.getPageStart(), event.getPageEnd());
        }
    }

    @Subscribe
    public void transactionExtracted(TransactionExtractedEvent event) {
        if(event.getPsbt().equals(getPSBT())) {
            txhex.setTransaction(getTransaction());
            highlightTxHex();
            txtree.refresh();
        }
    }

    @Subscribe
    public void transactionTabsClosed(TransactionTabsClosedEvent event) {
        for(TransactionTabData tabData : event.getClosedTransactionTabData()) {
            if(tabData.getTransactionData() == txdata) {
                EventManager.get().unregister(this);
            }
        }
    }

    @Subscribe
    public void newConnection(ConnectionEvent event) {
        //The server now connected need not be the one that reported the status, so it is asked again
        if(txdata.isServerReported(AppServices.get().getOpenWallets().keySet())) {
            txdata.setBlockTransaction(null);
            transactionsFetched = false;
        }

        if(!transactionsFetched) {
            fetchTransactions();
        }
    }

    @Subscribe
    public void openWallets(OpenWalletsEvent event) {
        if(!transactionsFetched) {
            fetchTransactions();
        }
    }

    @Subscribe
    public void psbtCombined(PSBTCombinedEvent event) {
        if(event.getPsbt() == getPSBT()) {
            boolean sequencesChanged = txdata.updateInputSequences();
            if(txdata.updateOutputScripts()) {
                EventManager.get().post(new TransactionOutputsChangedEvent(getTransaction()));
            } else if(sequencesChanged) {
                EventManager.get().post(new TransactionChangedEvent(getTransaction()));
            }

            txtree.refresh();
        }
    }

    @Subscribe
    public void psbtFinalized(PSBTFinalizedEvent event) {
        if(event.getPsbt() == getPSBT()) {
            txtree.refresh();
        }
    }

    @Subscribe
    public void psbtReordered(PSBTReorderedEvent event) {
        if(event.getPsbt() == getPSBT()) {
            txhex.setTransaction(getTransaction());
            highlightTxHex();
        }
    }

    @Subscribe
    public void hideAmountsStatusChanged(HideAmountsStatusEvent event) {
        setTxHexHideAmounts(event.isHideAmounts());
    }
}
package com.sparrowwallet.sparrow.control;

import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.scene.Node;
import javafx.scene.control.TreeItem;
import javafx.util.Callback;

import java.util.*;
import java.util.stream.Collectors;

public class RecursiveTreeItem<T> extends TreeItem<T> {
    private final Callback<T, ObservableList<T>> childrenFactory;
    private final Callback<T, Node> graphicsFactory;

    public RecursiveTreeItem(Callback<T, ObservableList<T>> childrenFactory){
        this(null, childrenFactory);
    }

    public RecursiveTreeItem(final T value, Callback<T, ObservableList<T>> childrenFactory){
        this(value, (item) -> null, childrenFactory);
    }

    public RecursiveTreeItem(final T value, Callback<T, Node> graphicsFactory, Callback<T, ObservableList<T>> childrenFactory){
        super(value, graphicsFactory.call(value));

        this.graphicsFactory = graphicsFactory;
        this.childrenFactory = childrenFactory;

        if(value != null) {
            addChildrenListener(value);
        }

        valueProperty().addListener((obs, oldValue, newValue)->{
            if(newValue != null){
                addChildrenListener(newValue);
            }
        });

        this.setExpanded(false);
    }

    private void addChildrenListener(T value){
        final ObservableList<T> children = childrenFactory.call(value);

        children.forEach(child ->  RecursiveTreeItem.this.getChildren().add(
                new RecursiveTreeItem<>(child, this.graphicsFactory, childrenFactory)));

        children.addListener((ListChangeListener<T>) change -> {
            //Children are removed and added in bulk, as doing so one at a time is quadratic in their number
            //Each item was created from the child it holds, so the removed children are matched by identity
            Set<T> removed = Collections.newSetFromMap(new IdentityHashMap<>());
            while(change.next()) {
                if(change.wasRemoved()) {
                    removed.addAll(change.getRemoved());
                }
            }

            //Removing first leaves the children at the positions the additions are reported for, and keeps a child that is both removed and added
            //They are removed with removeAll, which the tree table sees as one change, where removeIf is seen as one change for every removed child
            if(!removed.isEmpty()) {
                RecursiveTreeItem.this.getChildren().removeAll(RecursiveTreeItem.this.getChildren().stream().filter(treeItem -> removed.contains(treeItem.getValue())).collect(Collectors.toSet()));
            }

            change.reset();
            while(change.next()) {
                if(change.wasAdded()) {
                    List<TreeItem<T>> addedItems = new ArrayList<>(change.getAddedSize());
                    for(T added : change.getAddedSubList()) {
                        addedItems.add(new RecursiveTreeItem<>(added, this.graphicsFactory, childrenFactory));
                    }

                    if(change.getFrom() >= RecursiveTreeItem.this.getChildren().size()) {
                        RecursiveTreeItem.this.getChildren().addAll(addedItems);
                    } else {
                        RecursiveTreeItem.this.getChildren().addAll(change.getFrom(), addedItems);
                    }
                }
            }
        });
    }
}
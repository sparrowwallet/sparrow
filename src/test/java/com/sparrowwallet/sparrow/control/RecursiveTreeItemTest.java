package com.sparrowwallet.sparrow.control;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.scene.control.TreeItem;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

public class RecursiveTreeItemTest {
    @Test
    public void addedChildrenKeepTheirOrder() {
        Item root = new Item("root");
        RecursiveTreeItem<Item> rootItem = new RecursiveTreeItem<>(root, Item::getChildren);

        root.getChildren().addAll(new Item("a"), new Item("b"), new Item("e"));
        assertItems(rootItem, root);

        root.getChildren().addAll(2, List.of(new Item("c"), new Item("d")));
        assertItems(rootItem, root);
        Assertions.assertEquals(List.of("a", "b", "c", "d", "e"), getNames(rootItem));

        root.getChildren().addFirst(new Item("first"));
        root.getChildren().add(new Item("last"));
        assertItems(rootItem, root);
    }

    @Test
    public void addedChildrenBringTheirOwnChildren() {
        Item root = new Item("root");
        RecursiveTreeItem<Item> rootItem = new RecursiveTreeItem<>(root, Item::getChildren);

        Item parent = new Item("parent");
        parent.getChildren().add(new Item("child"));
        root.getChildren().add(parent);

        TreeItem<Item> parentItem = rootItem.getChildren().getFirst();
        assertItems(parentItem, parent);

        parent.getChildren().add(new Item("another"));
        assertItems(parentItem, parent);
    }

    @Test
    public void removedChildrenAreRemoved() {
        Item root = new Item("root");
        for(int i = 0; i < 10; i++) {
            root.getChildren().add(new Item(Integer.toString(i)));
        }
        RecursiveTreeItem<Item> rootItem = new RecursiveTreeItem<>(root, Item::getChildren);
        assertItems(rootItem, root);

        root.getChildren().remove(3);
        assertItems(rootItem, root);

        root.getChildren().removeIf(item -> Integer.parseInt(item.name) % 2 == 0);
        assertItems(rootItem, root);
        Assertions.assertEquals(List.of("1", "5", "7", "9"), getNames(rootItem));

        root.getChildren().clear();
        Assertions.assertTrue(rootItem.getChildren().isEmpty());
    }

    @Test
    public void onlyTheRemovedChildIsRemovedWhereAnotherEqualsIt() {
        Item root = new Item("root");
        Item first = new Item("same");
        Item second = new Item("same");
        root.getChildren().addAll(first, new Item("other"), second);
        RecursiveTreeItem<Item> rootItem = new RecursiveTreeItem<>(root, Item::getChildren);

        root.getChildren().remove(2);
        assertItems(rootItem, root);
        Assertions.assertSame(first, rootItem.getChildren().getFirst().getValue());
    }

    @Test
    public void childrenAreReplaced() {
        Item root = new Item("root");
        RecursiveTreeItem<Item> rootItem = new RecursiveTreeItem<>(root, Item::getChildren);

        List<Item> items = new ArrayList<>();
        for(int i = 0; i < 20000; i++) {
            items.add(new Item(Integer.toString(i)));
        }
        root.getChildren().addAll(items);
        assertItems(rootItem, root);

        List<Item> replacements = new ArrayList<>();
        for(int i = 0; i < 20000; i++) {
            replacements.add(new Item(Integer.toString(i)));
        }
        root.getChildren().clear();
        root.getChildren().addAll(replacements);
        assertItems(rootItem, root);

        root.getChildren().setAll(items);
        assertItems(rootItem, root);
    }

    private static void assertItems(TreeItem<Item> treeItem, Item item) {
        Assertions.assertEquals(item.getChildren().size(), treeItem.getChildren().size());
        for(int i = 0; i < item.getChildren().size(); i++) {
            Assertions.assertSame(item.getChildren().get(i), treeItem.getChildren().get(i).getValue());
        }
    }

    private static List<String> getNames(TreeItem<Item> treeItem) {
        return treeItem.getChildren().stream().map(child -> child.getValue().name).collect(Collectors.toList());
    }

    private static class Item {
        private final String name;
        private final ObservableList<Item> children = FXCollections.observableArrayList();

        public Item(String name) {
            this.name = name;
        }

        public ObservableList<Item> getChildren() {
            return children;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Item item && name.equals(item.name);
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }
    }
}

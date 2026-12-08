package io.github.oqydhygf.pocket.scan;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;

/** Immutable AVL tree: a generation is captured in constant time, updates share unchanged nodes. */
final class SnapshotMap<K extends Comparable<K>, V> implements Iterable<Map.Entry<K, V>> {
    private record Node<K, V>(
            K key, V value, Node<K, V> left, Node<K, V> right, int height, int size) {}

    private final Node<K, V> root;

    SnapshotMap() {
        this(null);
    }

    private SnapshotMap(Node<K, V> root) {
        this.root = root;
    }

    int size() {
        return size(root);
    }

    V get(K key) {
        Node<K, V> node = root;
        while (node != null) {
            int comparison = key.compareTo(node.key);
            if (comparison == 0) return node.value;
            node = comparison < 0 ? node.left : node.right;
        }
        return null;
    }

    boolean containsKey(K key) {
        return get(key) != null;
    }

    SnapshotMap<K, V> put(K key, V value) {
        return new SnapshotMap<>(put(root, key, value));
    }

    SnapshotMap<K, V> remove(K key) {
        return new SnapshotMap<>(remove(root, key));
    }

    private Node<K, V> put(Node<K, V> node, K key, V value) {
        if (node == null) return node(key, value, null, null);
        int comparison = key.compareTo(node.key);
        if (comparison == 0) return node(key, value, node.left, node.right);
        return balance(
                comparison < 0
                        ? node(node.key, node.value, put(node.left, key, value), node.right)
                        : node(node.key, node.value, node.left, put(node.right, key, value)));
    }

    private Node<K, V> remove(Node<K, V> node, K key) {
        if (node == null) return null;
        int comparison = key.compareTo(node.key);
        if (comparison < 0)
            return balance(node(node.key, node.value, remove(node.left, key), node.right));
        if (comparison > 0)
            return balance(node(node.key, node.value, node.left, remove(node.right, key)));
        if (node.left == null) return node.right;
        if (node.right == null) return node.left;
        Node<K, V> next = node.right;
        while (next.left != null) next = next.left;
        return balance(node(next.key, next.value, node.left, remove(node.right, next.key)));
    }

    private static <K, V> Node<K, V> node(K key, V value, Node<K, V> left, Node<K, V> right) {
        return new Node<>(
                key,
                value,
                left,
                right,
                1 + Math.max(height(left), height(right)),
                1 + size(left) + size(right));
    }

    private static int height(Node<?, ?> node) {
        return node == null ? 0 : node.height;
    }

    private static int size(Node<?, ?> node) {
        return node == null ? 0 : node.size;
    }

    private static <K, V> Node<K, V> balance(Node<K, V> node) {
        if (height(node.left) - height(node.right) > 1) {
            if (height(node.left.left) < height(node.left.right))
                node = node(node.key, node.value, left(node.left), node.right);
            return right(node);
        }
        if (height(node.right) - height(node.left) > 1) {
            if (height(node.right.right) < height(node.right.left))
                node = node(node.key, node.value, node.left, right(node.right));
            return left(node);
        }
        return node;
    }

    private static <K, V> Node<K, V> left(Node<K, V> node) {
        Node<K, V> next = node.right;
        return node(
                next.key, next.value, node(node.key, node.value, node.left, next.left), next.right);
    }

    private static <K, V> Node<K, V> right(Node<K, V> node) {
        Node<K, V> next = node.left;
        return node(
                next.key,
                next.value,
                next.left,
                node(node.key, node.value, next.right, node.right));
    }

    @Override
    public Iterator<Map.Entry<K, V>> iterator() {
        return new Iterator<>() {
            final ArrayDeque<Node<K, V>> path = new ArrayDeque<>();

            {
                push(root);
            }

            private void push(Node<K, V> node) {
                while (node != null) {
                    path.push(node);
                    node = node.left;
                }
            }

            public boolean hasNext() {
                return !path.isEmpty();
            }

            public Map.Entry<K, V> next() {
                if (!hasNext()) throw new NoSuchElementException();
                Node<K, V> node = path.pop();
                push(node.right);
                return Map.entry(node.key, node.value);
            }
        };
    }
}

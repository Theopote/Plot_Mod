package com.plot.core.snap;

import com.plot.api.geometry.Vec2d;
import com.plot.core.model.Shape;
import com.plot.core.geometry.BoundingBox;

import java.util.*;

/**
 * 吸附计算专用的 R-tree 空间索引。
 * 与 {@link com.plot.core.spatial.SpatialIndex} 不同，仅服务于 SnapCalculator 的邻近查询。
 */
public class SnapSpatialIndex {
    private static final int MAX_ENTRIES = 16;
    private static final int MAX_DEPTH = 8;
    private final Node root;

    public SnapSpatialIndex() {
        root = new Node(0);
    }

    public void insert(Shape shape) {
        if (shape == null) return;
        BoundingBox bounds = shape.getBoundingBox();
        if (bounds == null) return;

        root.insert(new Entry(bounds, shape));
    }

    public List<Shape> queryNearby(Vec2d point, double radius) {
        List<Shape> result = new ArrayList<>();
        if (point == null || radius < 0) {
            return result;
        }
        BoundingBox searchBox = new BoundingBox(
                new Vec2d(point.x - radius, point.y - radius),
                new Vec2d(point.x + radius, point.y + radius)
        );
        root.search(searchBox, result);
        return result;
    }

    private static class Node {
        final int depth;
        boolean isLeaf = true;
        final List<Entry> entries = new ArrayList<>();
        final List<Node> children = new ArrayList<>();
        BoundingBox bounds = null;

        Node(int depth) {
            this.depth = depth;
        }

        private void expandBounds(BoundingBox entryBounds) {
            if (this.bounds == null) {
                this.bounds = entryBounds;
            } else {
                this.bounds = this.bounds.union(entryBounds);
            }
        }

        void insert(Entry entry) {
            expandBounds(entry.bounds);
            if (isLeaf) {
                entries.add(entry);
                if (entries.size() > MAX_ENTRIES && depth < MAX_DEPTH) {
                    splitNode();
                }
            } else {
                Node child = chooseSubtree(entry.bounds);
                child.insert(entry);
            }
        }

        Node chooseSubtree(BoundingBox entryBounds) {
            if (children.isEmpty()) {
                children.add(new Node(depth + 1));
            }

            Node bestChild = children.getFirst();
            double minEnlargement = Double.POSITIVE_INFINITY;

            for (Node child : children) {
                if (child.bounds == null) {
                    return child;
                }
                double currentArea = child.bounds.getWidth() * child.bounds.getHeight();
                BoundingBox unionBox = child.bounds.union(entryBounds);
                double newArea = unionBox.getWidth() * unionBox.getHeight();
                double enlargement = newArea - currentArea;
                if (enlargement < minEnlargement) {
                    minEnlargement = enlargement;
                    bestChild = child;
                }
            }

            return bestChild;
        }

        void search(BoundingBox searchBox, List<Shape> result) {
            if (bounds == null || !bounds.intersects(searchBox)) {
                return;
            }

            if (isLeaf) {
                for (Entry entry : entries) {
                    if (entry.bounds.intersects(searchBox)) {
                        result.add(entry.shape);
                    }
                }
            } else {
                for (Node child : children) {
                    child.search(searchBox, result);
                }
            }
        }

        void splitNode() {
            if (!isLeaf || entries.size() <= MAX_ENTRIES || bounds == null) {
                return;
            }
            Vec2d boxCenter = bounds.getCenter();
            double midX = boxCenter.x;
            double midY = boxCenter.y;

            List<Node> newChildren = new ArrayList<>(4);
            for (int i = 0; i < 4; i++) {
                newChildren.add(new Node(depth + 1));
            }

            List<Entry> oldEntries = new ArrayList<>(entries);
            entries.clear();
            isLeaf = false;

            for (Entry entry : oldEntries) {
                Vec2d entryCenter = entry.bounds.getCenter();
                int index = (entryCenter.x > midX ? 1 : 0) + (entryCenter.y > midY ? 2 : 0);
                Node target = newChildren.get(index);
                target.entries.add(entry);
                target.expandBounds(entry.bounds);
            }

            // 仅保留非空子节点，避免空子树参与遍历
            for (Node child : newChildren) {
                if (!child.entries.isEmpty()) {
                    children.add(child);
                }
            }
        }
    }

    private static class Entry {
        final BoundingBox bounds;
        final Shape shape;

        Entry(BoundingBox bounds, Shape shape) {
            this.bounds = bounds;
            this.shape = shape;
        }
    }
}

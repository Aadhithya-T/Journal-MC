package com.mcjournal.client.fauna;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Immutable articulated 3D model definition for a single fauna species.
 * Parts are guaranteed to be topologically ordered ({@code parentIndex < index})
 * so forward kinematics runs in a single linear pass.
 */
public final class FaunaModelDef {
    private final String speciesId;
    private final List<FaunaPartDef> parts;
    private final float boundingRadius;
    private final float defaultShadowRadius;

    private FaunaModelDef(String speciesId, List<FaunaPartDef> parts, float boundingRadius, float defaultShadowRadius) {
        this.speciesId = Objects.requireNonNull(speciesId, "speciesId");
        this.parts = List.copyOf(parts);
        this.boundingRadius = boundingRadius;
        this.defaultShadowRadius = defaultShadowRadius;
    }

    public String speciesId() {
        return speciesId;
    }

    public List<FaunaPartDef> parts() {
        return parts;
    }

    public int partCount() {
        return parts.size();
    }

    public FaunaPartDef part(int index) {
        return parts.get(index);
    }

    public float boundingRadius() {
        return boundingRadius;
    }

    public float defaultShadowRadius() {
        return defaultShadowRadius;
    }

    public static Builder builder(String speciesId) {
        return new Builder(speciesId);
    }

    public static final class Builder {
        private final String speciesId;
        private final List<FaunaPartDef> parts = new ArrayList<>();
        private float boundingRadius = 1.0f;
        private float defaultShadowRadius = 0.5f;

        private Builder(String speciesId) {
            if (speciesId == null || speciesId.isBlank()) {
                throw new IllegalArgumentException("speciesId must not be blank");
            }
            this.speciesId = speciesId;
        }

        public Builder boundingRadius(float radius) {
            if (!Float.isFinite(radius) || radius <= 0.0f) {
                throw new IllegalArgumentException("boundingRadius must be > 0");
            }
            this.boundingRadius = radius;
            return this;
        }

        public Builder shadowRadius(float radius) {
            if (!Float.isFinite(radius) || radius < 0.0f) {
                throw new IllegalArgumentException("defaultShadowRadius must be >= 0");
            }
            this.defaultShadowRadius = radius;
            return this;
        }

        /** Adds a root part ({@code parentIndex = -1}) and returns its part index. */
        public int addRoot(
            String name,
            float pivotX, float pivotY, float pivotZ,
            float offsetX, float offsetY, float offsetZ,
            float sizeX, float sizeY, float sizeZ,
            float baseRotX, float baseRotY, float baseRotZ,
            FaunaPartShape shape,
            FaunaColorRole colorRole,
            float shadeMultiplier,
            float emissiveFactor,
            FaunaAnimChannel animChannel
        ) {
            return addPart(new FaunaPartDef(
                name, -1,
                pivotX, pivotY, pivotZ,
                offsetX, offsetY, offsetZ,
                sizeX, sizeY, sizeZ,
                baseRotX, baseRotY, baseRotZ,
                shape, colorRole, shadeMultiplier, emissiveFactor, animChannel
            ));
        }

        /** Adds a child part attached to {@code parentIndex} and returns its part index. */
        public int addChild(
            int parentIndex,
            String name,
            float pivotX, float pivotY, float pivotZ,
            float offsetX, float offsetY, float offsetZ,
            float sizeX, float sizeY, float sizeZ,
            float baseRotX, float baseRotY, float baseRotZ,
            FaunaPartShape shape,
            FaunaColorRole colorRole,
            float shadeMultiplier,
            float emissiveFactor,
            FaunaAnimChannel animChannel
        ) {
            return addPart(new FaunaPartDef(
                name, parentIndex,
                pivotX, pivotY, pivotZ,
                offsetX, offsetY, offsetZ,
                sizeX, sizeY, sizeZ,
                baseRotX, baseRotY, baseRotZ,
                shape, colorRole, shadeMultiplier, emissiveFactor, animChannel
            ));
        }

        /**
         * Adds a left/right symmetric pair under {@code parentIndex}.
         * Left uses {@code +X, +rotY, +rotZ}; right mirrors {@code -X, -rotY, -rotZ} while keeping {@code rotX}.
         *
         * @return {@code int[]{leftIndex, rightIndex}}
         */
        public int[] addSymmetricPair(
            int parentIndex,
            String baseName,
            float pivotX, float pivotY, float pivotZ,
            float offsetX, float offsetY, float offsetZ,
            float sizeX, float sizeY, float sizeZ,
            float baseRotX, float baseRotY, float baseRotZ,
            FaunaPartShape shape,
            FaunaColorRole colorRole,
            float shadeMultiplier,
            float emissiveFactor,
            FaunaAnimChannel leftChannel,
            FaunaAnimChannel rightChannel
        ) {
            int left = addChild(
                parentIndex, baseName + "_l",
                pivotX, pivotY, pivotZ,
                offsetX, offsetY, offsetZ,
                sizeX, sizeY, sizeZ,
                baseRotX, baseRotY, baseRotZ,
                shape, colorRole, shadeMultiplier, emissiveFactor, leftChannel
            );
            int right = addChild(
                parentIndex, baseName + "_r",
                -pivotX, pivotY, pivotZ,
                -offsetX, offsetY, offsetZ,
                sizeX, sizeY, sizeZ,
                baseRotX, -baseRotY, -baseRotZ,
                shape, colorRole, shadeMultiplier, emissiveFactor, rightChannel
            );
            return new int[]{left, right};
        }

        /**
         * Convenience for adding symmetric outer parts under symmetric left/right parents
         * (e.g. outer wingtips, claw pincers, antler tines, hooves).
         */
        public int[] addSymmetricChildren(
            int[] parentPair,
            String baseName,
            float pivotX, float pivotY, float pivotZ,
            float offsetX, float offsetY, float offsetZ,
            float sizeX, float sizeY, float sizeZ,
            float baseRotX, float baseRotY, float baseRotZ,
            FaunaPartShape shape,
            FaunaColorRole colorRole,
            float shadeMultiplier,
            float emissiveFactor,
            FaunaAnimChannel leftChannel,
            FaunaAnimChannel rightChannel
        ) {
            int left = addChild(
                parentPair[0], baseName + "_l",
                pivotX, pivotY, pivotZ,
                offsetX, offsetY, offsetZ,
                sizeX, sizeY, sizeZ,
                baseRotX, baseRotY, baseRotZ,
                shape, colorRole, shadeMultiplier, emissiveFactor, leftChannel
            );
            int right = addChild(
                parentPair[1], baseName + "_r",
                -pivotX, pivotY, pivotZ,
                -offsetX, offsetY, offsetZ,
                sizeX, sizeY, sizeZ,
                baseRotX, -baseRotY, -baseRotZ,
                shape, colorRole, shadeMultiplier, emissiveFactor, rightChannel
            );
            return new int[]{left, right};
        }

        public int addPart(FaunaPartDef part) {
            Objects.requireNonNull(part, "part");
            int idx = parts.size();
            if (part.parentIndex() >= idx) {
                throw new IllegalArgumentException(
                    "Topological order violated for " + speciesId + "." + part.name()
                        + ": parentIndex=" + part.parentIndex() + " >= index=" + idx
                );
            }
            parts.add(part);
            return idx;
        }

        public FaunaModelDef build() {
            if (parts.isEmpty()) {
                throw new IllegalStateException("Model " + speciesId + " must contain at least one part");
            }
            if (parts.size() > FaunaPoseEvaluator.MAX_PARTS) {
                throw new IllegalStateException(
                    "Model " + speciesId + " exceeds MAX_PARTS (" + FaunaPoseEvaluator.MAX_PARTS + "): " + parts.size()
                );
            }
            for (int i = 0; i < parts.size(); i++) {
                int p = parts.get(i).parentIndex();
                if (p < -1 || p >= i) {
                    throw new IllegalStateException(
                        "Invalid topological order in " + speciesId + " at part " + i + " (parent=" + p + ")"
                    );
                }
            }
            return new FaunaModelDef(speciesId, parts, boundingRadius, defaultShadowRadius);
        }
    }
}

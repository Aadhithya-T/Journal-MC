package com.mcjournal.client.fauna;

import java.util.Objects;

/**
 * Immutable definition of a single articulated body part inside a {@link FaunaModelDef}.
 *
 * <p>Coordinate conventions (model local space):
 * <ul>
 *   <li>{@code +Z} is forward (head/snout faces {@code +Z}), {@code +Y} is up, {@code +X} is left (RH coords).</li>
 *   <li>Grounded species rest with feet/hooves/paws flush at {@code y = 0.0}.</li>
 *   <li>{@code pivot*} is relative to the parent part's pivot (or model origin when {@code parentIndex == -1}).</li>
 *   <li>{@code offset*} is the center of the shape relative to THIS part's pivot after rotation.</li>
 *   <li>{@code baseRot*} uses intrinsic <b>YXZ</b> Euler order ({@code Ry(yaw) * Rx(pitch) * Rz(roll)}) in radians.</li>
 * </ul>
 */
public record FaunaPartDef(
    String name,
    int parentIndex,
    float pivotX,
    float pivotY,
    float pivotZ,
    float offsetX,
    float offsetY,
    float offsetZ,
    float sizeX,
    float sizeY,
    float sizeZ,
    float baseRotX,
    float baseRotY,
    float baseRotZ,
    FaunaPartShape shape,
    FaunaColorRole colorRole,
    float shadeMultiplier,
    float emissiveFactor,
    FaunaAnimChannel animChannel
) {
    public FaunaPartDef {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Part name must not be blank");
        }
        if (parentIndex < -1) {
            throw new IllegalArgumentException("parentIndex must be >= -1 for part " + name + ": " + parentIndex);
        }
        requireFinite(name, "pivotX", pivotX);
        requireFinite(name, "pivotY", pivotY);
        requireFinite(name, "pivotZ", pivotZ);
        requireFinite(name, "offsetX", offsetX);
        requireFinite(name, "offsetY", offsetY);
        requireFinite(name, "offsetZ", offsetZ);
        requirePositiveFinite(name, "sizeX", sizeX);
        requirePositiveFinite(name, "sizeY", sizeY);
        requirePositiveFinite(name, "sizeZ", sizeZ);
        requireFinite(name, "baseRotX", baseRotX);
        requireFinite(name, "baseRotY", baseRotY);
        requireFinite(name, "baseRotZ", baseRotZ);
        requireFinite(name, "shadeMultiplier", shadeMultiplier);
        requireFinite(name, "emissiveFactor", emissiveFactor);
        if (shadeMultiplier < 0.0f) {
            throw new IllegalArgumentException("shadeMultiplier must be >= 0 for part " + name);
        }
        if (emissiveFactor < 0.0f) {
            throw new IllegalArgumentException("emissiveFactor must be >= 0 for part " + name);
        }
        Objects.requireNonNull(shape, "shape");
        Objects.requireNonNull(colorRole, "colorRole");
        Objects.requireNonNull(animChannel, "animChannel");
    }

    private static void requireFinite(String partName, String field, float value) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException(field + " must be finite for part " + partName + ": " + value);
        }
    }

    private static void requirePositiveFinite(String partName, String field, float value) {
        if (!Float.isFinite(value) || value <= 0.0f) {
            throw new IllegalArgumentException(field + " must be > 0 and finite for part " + partName + ": " + value);
        }
    }
}

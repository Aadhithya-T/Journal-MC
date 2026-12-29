package com.mcjournal.client.fauna;

/**
 * Faceted unit-bounds geometry primitives for articulated fauna parts.
 * Every shape lies strictly within {@code [-0.5, +0.5]^3} and emits CCW
 * outward-winding triangles with flat per-face unit normals.
 */
public enum FaunaPartShape {
    BOX(buildHexahedron(
        // Front (+Z) bottom-left, bottom-right, top-right, top-left
        -0.5f, -0.5f,  0.5f,   0.5f, -0.5f,  0.5f,   0.5f,  0.5f,  0.5f,  -0.5f,  0.5f,  0.5f,
        // Back (-Z) bottom-left, bottom-right, top-right, top-left (in +X/+Y axes)
        -0.5f, -0.5f, -0.5f,   0.5f, -0.5f, -0.5f,   0.5f,  0.5f, -0.5f,  -0.5f,  0.5f, -0.5f
    )),
    TAPER_Z_FWD(buildHexahedron(
        // Tapered +Z snout/beak/rostrum face
        -0.27f, -0.29f,  0.5f,   0.27f, -0.29f,  0.5f,   0.25f,  0.25f,  0.5f,  -0.25f,  0.25f,  0.5f,
        // Full -Z base face
        -0.5f,  -0.5f,  -0.5f,   0.5f,  -0.5f,  -0.5f,   0.5f,   0.5f,  -0.5f,  -0.5f,   0.5f,  -0.5f
    )),
    TAPER_Y_UP(buildHexahedron(
        // Front (+Z): full bottom, tapered top
        -0.5f, -0.5f,  0.5f,   0.5f, -0.5f,  0.5f,   0.22f,  0.5f,  0.24f,  -0.22f,  0.5f,  0.24f,
        // Back (-Z): full bottom, tapered top
        -0.5f, -0.5f, -0.5f,   0.5f, -0.5f, -0.5f,   0.22f,  0.5f, -0.24f,  -0.22f,  0.5f, -0.24f
    )),
    WEDGE_TAIL(buildHexahedron(
        // Narrower/taller base at +Z (attaches to rump/tail-stock)
        -0.30f, -0.45f,  0.5f,   0.30f, -0.45f,  0.5f,   0.30f,  0.45f,  0.5f,  -0.30f,  0.45f,  0.5f,
        // Wide flattened trailing fan at -Z
        -0.5f,  -0.14f, -0.5f,   0.5f,  -0.14f, -0.5f,   0.5f,   0.14f, -0.5f,  -0.5f,   0.14f, -0.5f
    )),
    DIAMOND_WING(buildDiamondWing());

    private static final int VERTS_PER_TRI = 3;

    /** Interleaved flat positions: x, y, z per vertex (length = triangleCount * 9). */
    private final float[] positions;
    /** Interleaved flat outward unit normals: nx, ny, nz per vertex (length = triangleCount * 9). */
    private final float[] normals;
    private final int triangleCount;

    FaunaPartShape(MeshData data) {
        this.positions = data.positions;
        this.normals = data.normals;
        this.triangleCount = data.positions.length / 9;
    }

    public int triangleCount() {
        return triangleCount;
    }

    public int vertexCount() {
        return triangleCount * VERTS_PER_TRI;
    }

    /** Returns a copy of unit-space triangle vertex positions (x, y, z per vertex). */
    public float[] copyPositions() {
        return positions.clone();
    }

    /** Returns a copy of unit-space flat outward normals (nx, ny, nz per vertex). */
    public float[] copyNormals() {
        return normals.clone();
    }

    /** Reads unit-space vertex position directly without allocation. */
    public float getPosX(int vertexIndex) {
        return positions[vertexIndex * 3];
    }

    public float getPosY(int vertexIndex) {
        return positions[vertexIndex * 3 + 1];
    }

    public float getPosZ(int vertexIndex) {
        return positions[vertexIndex * 3 + 2];
    }

    /** Reads unit-space flat face normal directly without allocation. */
    public float getNormalX(int vertexIndex) {
        return normals[vertexIndex * 3];
    }

    public float getNormalY(int vertexIndex) {
        return normals[vertexIndex * 3 + 1];
    }

    public float getNormalZ(int vertexIndex) {
        return normals[vertexIndex * 3 + 2];
    }

    /**
     * Transforms all triangles of this shape by the part's offset, size, and column-major 4x4 joint matrix,
     * invoking {@code consumer} once per vertex in CCW outward order.
     */
    public void emitTriangles(FaunaPartDef part, float[] jointMatrix, int matrixOffset, VertexConsumer consumer) {
        float m00 = jointMatrix[matrixOffset],      m01 = jointMatrix[matrixOffset + 1],  m02 = jointMatrix[matrixOffset + 2];
        float m10 = jointMatrix[matrixOffset + 4],  m11 = jointMatrix[matrixOffset + 5],  m12 = jointMatrix[matrixOffset + 6];
        float m20 = jointMatrix[matrixOffset + 8],  m21 = jointMatrix[matrixOffset + 9],  m22 = jointMatrix[matrixOffset + 10];
        float m30 = jointMatrix[matrixOffset + 12], m31 = jointMatrix[matrixOffset + 13], m32 = jointMatrix[matrixOffset + 14];

        float ox = part.offsetX(), oy = part.offsetY(), oz = part.offsetZ();
        float sx = part.sizeX(), sy = part.sizeY(), sz = part.sizeZ();

        // Scale non-uniformly into local space; normals transform by inverse-transpose of diag(sx, sy, sz) * R
        // (for orthonormal rotation R, simply divide local normal by (sx, sy, sz) then rotate and renormalize).
        float isx = 1.0f / sx;
        float isy = 1.0f / sy;
        float isz = 1.0f / sz;

        int vCount = vertexCount();
        for (int i = 0; i < vCount; i++) {
            int base = i * 3;
            float lx = ox + positions[base] * sx;
            float ly = oy + positions[base + 1] * sy;
            float lz = oz + positions[base + 2] * sz;

            float wx = m00 * lx + m10 * ly + m20 * lz + m30;
            float wy = m01 * lx + m11 * ly + m21 * lz + m31;
            float wz = m02 * lx + m12 * ly + m22 * lz + m32;

            float lnx = normals[base] * isx;
            float lny = normals[base + 1] * isy;
            float lnz = normals[base + 2] * isz;

            float wnx = m00 * lnx + m10 * lny + m20 * lnz;
            float wny = m01 * lnx + m11 * lny + m21 * lnz;
            float wnz = m02 * lnx + m12 * lny + m22 * lnz;
            float nLen = (float) Math.sqrt(wnx * wnx + wny * wny + wnz * wnz);
            if (nLen > 1e-6f) {
                float inv = 1.0f / nLen;
                wnx *= inv;
                wny *= inv;
                wnz *= inv;
            } else {
                wnx = 0.0f;
                wny = 1.0f;
                wnz = 0.0f;
            }

            consumer.accept(wx, wy, wz, wnx, wny, wnz);
        }
    }

    @FunctionalInterface
    public interface VertexConsumer {
        void accept(float px, float py, float pz, float nx, float ny, float nz);
    }

    private record MeshData(float[] positions, float[] normals) {}

    private static MeshData buildHexahedron(
        // Front (+Z): 0=BL, 1=BR, 2=TR, 3=TL
        float f0x, float f0y, float f0z,
        float f1x, float f1y, float f1z,
        float f2x, float f2y, float f2z,
        float f3x, float f3y, float f3z,
        // Back (-Z): 4=BL, 5=BR, 6=TR, 7=TL
        float b0x, float b0y, float b0z,
        float b1x, float b1y, float b1z,
        float b2x, float b2y, float b2z,
        float b3x, float b3y, float b3z
    ) {
        MeshBuilder mb = new MeshBuilder(12);
        // +Z front
        mb.addQuad(f0x, f0y, f0z, f1x, f1y, f1z, f2x, f2y, f2z, f3x, f3y, f3z);
        // -Z back
        mb.addQuad(b1x, b1y, b1z, b0x, b0y, b0z, b3x, b3y, b3z, b2x, b2y, b2z);
        // +X side
        mb.addQuad(f1x, f1y, f1z, b1x, b1y, b1z, b2x, b2y, b2z, f2x, f2y, f2z);
        // -X side
        mb.addQuad(b0x, b0y, b0z, f0x, f0y, f0z, f3x, f3y, f3z, b3x, b3y, b3z);
        // +Y top
        mb.addQuad(f3x, f3y, f3z, f2x, f2y, f2z, b2x, b2y, b2z, b3x, b3y, b3z);
        // -Y bottom
        mb.addQuad(b0x, b0y, b0z, b1x, b1y, b1z, f1x, f1y, f1z, f0x, f0y, f0z);
        return mb.build();
    }

    /**
     * Symmetric faceted diamond airfoil in YZ, spanning full [-0.5, +0.5] along X.
     * Thickest along mid-chord (z = 0.08), razor-sleek at leading (+Z) and trailing (-Z) edges.
     */
    private static MeshData buildDiamondWing() {
        float xl = -0.5f, xr = 0.5f;
        // Cross-section in YZ (CCW when viewed from +X): leading, top ridge, trailing, bottom ridge
        float lz =  0.5f, ly =  0.04f;
        float tz =  0.08f, ty =  0.5f;
        float bz = -0.5f, by = -0.02f;
        float dz =  0.08f, dy = -0.5f;

        MeshBuilder mb = new MeshBuilder(12);
        // Upper-front slope
        mb.addQuad(xl, ly, lz, xr, ly, lz, xr, ty, tz, xl, ty, tz);
        // Upper-rear slope
        mb.addQuad(xl, ty, tz, xr, ty, tz, xr, by, bz, xl, by, bz);
        // Lower-rear slope
        mb.addQuad(xl, by, bz, xr, by, bz, xr, dy, dz, xl, dy, dz);
        // Lower-front slope
        mb.addQuad(xl, dy, dz, xr, dy, dz, xr, ly, lz, xl, ly, lz);
        // +X cap (CCW looking down from +X toward origin)
        mb.addQuad(xr, ly, lz, xr, dy, dz, xr, by, bz, xr, ty, tz);
        // -X cap (CCW looking from -X toward origin)
        mb.addQuad(xl, ly, lz, xl, ty, tz, xl, by, bz, xl, dy, dz);
        return mb.build();
    }

    private static final class MeshBuilder {
        private final float[] positions;
        private final float[] normals;
        private int cursor;

        MeshBuilder(int triCount) {
            this.positions = new float[triCount * 9];
            this.normals = new float[triCount * 9];
        }

        void addQuad(
            float ax, float ay, float az,
            float bx, float by, float bz,
            float cx, float cy, float cz,
            float dx, float dy, float dz
        ) {
            addTri(ax, ay, az, bx, by, bz, cx, cy, cz);
            addTri(ax, ay, az, cx, cy, cz, dx, dy, dz);
        }

        void addTri(
            float ax, float ay, float az,
            float bx, float by, float bz,
            float cx, float cy, float cz
        ) {
            float e1x = bx - ax, e1y = by - ay, e1z = bz - az;
            float e2x = cx - ax, e2y = cy - ay, e2z = cz - az;
            float nx = e1y * e2z - e1z * e2y;
            float ny = e1z * e2x - e1x * e2z;
            float nz = e1x * e2y - e1y * e2x;
            float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len > 1e-7f) {
                float inv = 1.0f / len;
                nx *= inv;
                ny *= inv;
                nz *= inv;
            }

            positions[cursor] = ax;     positions[cursor + 1] = ay; positions[cursor + 2] = az;
            positions[cursor + 3] = bx; positions[cursor + 4] = by; positions[cursor + 5] = bz;
            positions[cursor + 6] = cx; positions[cursor + 7] = cy; positions[cursor + 8] = cz;

            normals[cursor] = nx;     normals[cursor + 1] = ny; normals[cursor + 2] = nz;
            normals[cursor + 3] = nx; normals[cursor + 4] = ny; normals[cursor + 5] = nz;
            normals[cursor + 6] = nx; normals[cursor + 7] = ny; normals[cursor + 8] = nz;
            cursor += 9;
        }

        MeshData build() {
            return new MeshData(positions, normals);
        }
    }
}

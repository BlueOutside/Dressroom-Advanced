package dev.denver.dressroomadvanced;

/** Column-major libGDX matrix projection with homogeneous near/far/viewport clipping. */
final class MeshProjection {
    interface Polygon { void add(float[] xy, int points); }
    static float[] multiply(float[] a, float[] b) {
        float[] result = new float[16];
        for (int col = 0; col < 4; col++) for (int row = 0; row < 4; row++)
            for (int k = 0; k < 4; k++) result[col * 4 + row] += a[k * 4 + row] * b[col * 4 + k];
        return result;
    }
    static void triangles(float[] positions, short[] indices, int offset, int count,
            float[] matrix, int width, int height, Polygon sink) {
        if (offset < 0 || count <= 0 || matrix.length != 16 || width <= 0 || height <= 0) return;
        float[] first = new float[48], second = new float[48], xy = new float[24];
        int end = Math.min(indices.length, offset + count);
        for (int base = offset; base + 2 < end; base += 3) {
            boolean valid = true;
            for (int j = 0; j < 3; j++) {
                int index = (indices[base + j] & 65535) * 3;
                if (index + 2 >= positions.length) { valid = false; break; }
                float x = positions[index], y = positions[index + 1], z = positions[index + 2];
                for (int row = 0; row < 4; row++) {
                    float value = matrix[row] * x + matrix[4 + row] * y + matrix[8 + row] * z + matrix[12 + row];
                    if (!Float.isFinite(value)) valid = false;
                    first[j * 4 + row] = value;
                }
            }
            if (!valid) continue;
            float[] input = first, output = second;
            int points = 3;
            for (int plane = 0; plane < 6 && points > 0; plane++) {
                int produced = 0, previous = (points - 1) * 4;
                float before = distance(input, previous, plane);
                for (int i = 0; i < points; i++) {
                    int current = i * 4;
                    float after = distance(input, current, plane);
                    if ((before >= 0) != (after >= 0)) {
                        float t = before / (before - after);
                        for (int c = 0; c < 4; c++) output[produced * 4 + c] =
                                input[previous + c] + t * (input[current + c] - input[previous + c]);
                        produced++;
                    }
                    if (after >= 0) {
                        System.arraycopy(input, current, output, produced * 4, 4);
                        produced++;
                    }
                    before = after; previous = current;
                }
                points = produced;
                float[] swap = input; input = output; output = swap;
            }
            if (points < 3) continue;
            for (int i = 0; i < points; i++) {
                float w = input[i * 4 + 3];
                if (w <= 1e-6f) { valid = false; break; }
                xy[i * 2] = (input[i * 4] / w + 1f) * .5f * width;
                xy[i * 2 + 1] = (1f - input[i * 4 + 1] / w) * .5f * height;
            }
            if (valid) sink.add(xy, points);
        }
    }
    private static float distance(float[] p, int base, int plane) {
        float value = p[base + plane / 2];
        return p[base + 3] + ((plane & 1) == 0 ? value : -value);
    }
}

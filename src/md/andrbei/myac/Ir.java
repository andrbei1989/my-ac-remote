package md.andrbei.myac;

/** Сигнал кнопки LED с пульта: длительности импульсов и пауз в микросекундах. */
final class Ir {
    private Ir() {}

    static int[] pattern(int way) {
        int[] out = new int[200];
        int n = 0;
        long data = 0xA208FFFFFF75L;
        for (int k = 0; k < 2; k++) {
            boolean midea = way == 1;
            out[n++] = midea ? 4480 : 4692;
            out[n++] = midea ? 4480 : 4416;
            for (int i = 47; i >= 0; i--) {
                boolean one;
                if (midea) {
                    one = (data >> i & 1) == 1;
                } else {
                    // 24 бита, после каждого байта он же наоборот
                    int b = 0xB5F5A5 >> (i / 16 * 8) & 0xFF;
                    if (i % 16 < 8) b = ~b;
                    one = (b >> (i % 8) & 1) == 1;
                }
                out[n++] = midea ? 560 : 552;
                out[n++] = one ? (midea ? 1680 : 1656) : (midea ? 560 : 552);
            }
            out[n++] = midea ? 560 : 552;
            out[n++] = midea ? 5600 : 5244;
            data = ~data;
        }
        return out;
    }
}

package g;

import java.util.List;

public class d {
    private static final d INSTANCE = new d();
    public List<String> skipped = List.of();

    public static d k() { return INSTANCE; }
    public void q(String owner, List<String> packages) { skipped = List.copyOf(packages); }
}

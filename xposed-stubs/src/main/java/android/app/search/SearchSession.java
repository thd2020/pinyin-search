package android.app.search;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

public final class SearchSession {
    public void query(Query input, Executor callbackExecutor, Consumer<List<SearchTarget>> callback) {}
}

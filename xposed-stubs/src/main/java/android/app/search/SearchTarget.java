package android.app.search;

import android.os.Bundle;
import android.os.UserHandle;

public final class SearchTarget {
    public static final int RESULT_TYPE_APPLICATION = 1;

    public int getResultType() { return 0; }
    public String getLayoutType() { return null; }
    public String getId() { return null; }
    public String getParentId() { return null; }
    public String getPackageName() { return null; }
    public UserHandle getUserHandle() { return null; }
    public Bundle getExtras() { return null; }

    public static final class Builder {
        public Builder(int resultType, String layoutType, String id) {}
        public Builder setPackageName(String packageName) { return this; }
        public Builder setUserHandle(UserHandle userHandle) { return this; }
        public Builder setExtras(Bundle extras) { return this; }
        public Builder setScore(float score) { return this; }
        public SearchTarget build() { return null; }
    }
}

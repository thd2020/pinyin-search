package android.app.search;

import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;

public final class Query implements Parcelable {
    public String getInput() { return null; }
    public long getTimestampMillis() { return 0L; }
    public Bundle getExtras() { return null; }
    @Override public int describeContents() { return 0; }
    @Override public void writeToParcel(Parcel dest, int flags) {}
}

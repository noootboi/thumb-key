package com.thumbkeytest.autofill;

import android.app.PendingIntent;
import android.app.assist.AssistStructure;
import android.content.Intent;
import android.os.CancellationSignal;
import android.util.Log;
import android.service.autofill.AutofillService;
import android.service.autofill.Dataset;
import android.service.autofill.FillCallback;
import android.service.autofill.FillRequest;
import android.service.autofill.FillResponse;
import android.service.autofill.InlinePresentation;
import android.service.autofill.SaveCallback;
import android.service.autofill.SaveRequest;
import android.view.autofill.AutofillId;
import android.view.autofill.AutofillValue;
import android.view.inputmethod.InlineSuggestionsRequest;
import android.widget.RemoteViews;
import android.widget.inline.InlinePresentationSpec;
import androidx.autofill.inline.UiVersions;
import androidx.autofill.inline.v1.InlineSuggestionUi;

// Offers one made-up login, "test-user", for whichever text box has focus, as a chip the
// keyboard shows
public class FakeAutofillService extends AutofillService {
    @Override
    public void onFillRequest(FillRequest request, CancellationSignal signal, FillCallback callback) {
        AssistStructure structure = request.getFillContexts().get(request.getFillContexts().size() - 1).getStructure();
        AutofillId id = null;
        for (int i = 0; i < structure.getWindowNodeCount() && id == null; i++) {
            id = focused(structure.getWindowNodeAt(i).getRootViewNode());
        }
        InlineSuggestionsRequest inline = request.getInlineSuggestionsRequest();
        Log.d("FakeAutofill", "Fill request: focused=" + (id != null) + " inline=" + (inline != null)
                + " specs=" + (inline == null ? 0 : inline.getInlinePresentationSpecs().size()));
        if (id == null || inline == null || inline.getInlinePresentationSpecs().isEmpty()) {
            callback.onSuccess(null);
            return;
        }
        InlinePresentationSpec spec = inline.getInlinePresentationSpecs().get(0);
        if (!UiVersions.getVersions(spec.getStyle()).contains(UiVersions.INLINE_UI_VERSION_1)) {
            callback.onSuccess(null);
            return;
        }
        PendingIntent attribution = PendingIntent.getActivity(
                this, 0, new Intent(), PendingIntent.FLAG_IMMUTABLE);
        InlinePresentation chip = new InlinePresentation(
                InlineSuggestionUi.newContentBuilder(attribution)
                        .setTitle("test-user")
                        .setSubtitle("Test logins")
                        .build()
                        .getSlice(),
                spec,
                false);
        RemoteViews menu = new RemoteViews(getPackageName(), android.R.layout.simple_list_item_1);
        menu.setTextViewText(android.R.id.text1, "test-user");
        Dataset dataset = new Dataset.Builder()
                .setValue(id, AutofillValue.forText("test-user"), menu, chip)
                .build();
        callback.onSuccess(new FillResponse.Builder().addDataset(dataset).build());
    }

    private static AutofillId focused(AssistStructure.ViewNode node) {
        if (node == null) return null;
        if (node.isFocused() && node.getAutofillId() != null) return node.getAutofillId();
        for (int i = 0; i < node.getChildCount(); i++) {
            AutofillId found = focused(node.getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    @Override
    public void onSaveRequest(SaveRequest request, SaveCallback callback) {
        callback.onSuccess();
    }
}

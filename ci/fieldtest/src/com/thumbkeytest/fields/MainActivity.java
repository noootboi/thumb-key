package com.thumbkeytest.fields;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;

// A text box set up like another app's, with the input type and IME options given in the intent
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        EditText field = new EditText(this);
        field.setInputType(intent.getIntExtra("inputType", InputType.TYPE_CLASS_TEXT));
        field.setImeOptions(intent.getIntExtra("imeOptions", 0));
        field.setHint("Field test");
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 160, 32, 32);
        root.addView(field, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        setContentView(root);
        field.requestFocus();
    }
}

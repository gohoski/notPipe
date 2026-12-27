package io.github.gohoski.notpipe.util;

import android.annotation.TargetApi;
import android.content.Context;
import android.os.IBinder;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.TextView;

import io.github.gohoski.notpipe.NotPipe;

public final class SearchKeyboard {
    private SearchKeyboard() {
    }

    public static void bindSearchAction(TextView field, final View searchButton) {
        if (NotPipe.SDK >= 3) {
            Api3.bindSearchAction(field, searchButton);
        } else {
            field.setOnKeyListener(new View.OnKeyListener() {
                public boolean onKey(View view, int keyCode, KeyEvent event) {
                    if (keyCode != KeyEvent.KEYCODE_ENTER) return false;
                    if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                        searchButton.performClick();
                    }
                    return true;
                }
            });
        }
    }

    public static void showSoftInput(View field) {
        if (NotPipe.SDK >= 3 && field != null) {
            Api3.showSoftInput(field);
        }
    }

    public static void hideSoftInput(View field) {
        if (NotPipe.SDK >= 3 && field != null) {
            Api3.hideSoftInput(field);
        }
    }

    @TargetApi(3)
    private static final class Api3 {
        static void bindSearchAction(TextView field, final View searchButton) {
            field.setOnEditorActionListener(new TextView.OnEditorActionListener() {
                public boolean onEditorAction(TextView view, int actionId, KeyEvent event) {
                    boolean enterDown = event != null && event.getAction() == KeyEvent.ACTION_DOWN
                            && event.getKeyCode() == KeyEvent.KEYCODE_ENTER;
                    if (actionId == EditorInfo.IME_ACTION_SEARCH || enterDown) {
                        searchButton.performClick();
                        return true;
                    }
                    return false;
                }
            });
        }

        static void showSoftInput(View field) {
            InputMethodManager inputMethod = (InputMethodManager) field.getContext()
                    .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (inputMethod != null) {
                inputMethod.showSoftInput(field, 0);
            }
        }

        static void hideSoftInput(View field) {
            IBinder token = field.getWindowToken();
            if (token == null) return;

            InputMethodManager inputMethod = (InputMethodManager) field.getContext()
                    .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (inputMethod != null) {
                inputMethod.hideSoftInputFromWindow(token, 0);
            }
        }
    }
}

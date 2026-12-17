package app.template.extension.xswipe;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.Iterator;

/**
 * Export/import the X login token (AccountManager account) as JSON via the clipboard,
 * so a signed-in profile can hand its session to another profile/device where the
 * Play Integrity login check fails (e.g. Secure Folder). Reachable from its own
 * launcher icon, before and after signing in. The exported text is a full credential.
 */
public final class LoginTokenActivity extends Activity {

    // The Piko clone patch renames the account type to the new package name
    // (com.twitter.android.piko.auth.login), so derive it at runtime.
    private String accountType() {
        return getPackageName() + ".auth.login";
    }
    private static final String TOKEN_TYPE = "com.twitter.android.oauth.token";
    private static final String SECRET_TYPE = "com.twitter.android.oauth.token.secret";
    private static final String[] USER_DATA_KEYS = {
            "account_user_id",
            "account_state",
            "account_field_version",
            "account_user_type",
            "account_settings",
            "account_teams_contributor",
            "account_teams_contributees",
            "account_user_info",
            "account_can_access_x_payments",
            "account_is_x_payments_enrolled",
            "com.twitter.android.oauth.token.teamsContributeeUserId"
    };

    private EditText text;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("X login token");
        title.setTextColor(Color.WHITE);
        title.setTextSize(24);
        root.addView(title);

        TextView note = new TextView(this);
        note.setText("Export copies the signed-in account as JSON. Import reads JSON from the "
                + "box below (or the clipboard) and adds the account, then reopen X.\n\n"
                + "The exported text is a full credential: never send it to anyone, "
                + "and clear the clipboard after importing.");
        note.setTextColor(Color.LTGRAY);
        note.setPadding(0, pad / 2, 0, pad);
        root.addView(note);

        Button export = new Button(this);
        export.setText("Export token (copy)");
        export.setOnClickListener(v -> {
            if (checkSelfPermission(android.Manifest.permission.GET_ACCOUNTS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.GET_ACCOUNTS}, 1);
            } else {
                exportToken();
            }
        });
        root.addView(export);

        Button importButton = new Button(this);
        importButton.setText("Import token");
        importButton.setOnClickListener(v -> importToken());
        root.addView(importButton);

        text = new EditText(this);
        text.setHint("Paste exported JSON here, or leave empty to use the clipboard");
        text.setTextColor(Color.WHITE);
        text.setHintTextColor(Color.GRAY);
        text.setGravity(Gravity.TOP);
        text.setMinLines(6);
        root.addView(text);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == 1 && results.length > 0
                && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            exportToken();
        } else if (requestCode == 1) {
            toast("Accounts permission is needed to export");
        }
    }

    private void exportToken() {
        try {
            AccountManager am = AccountManager.get(this);
            Account[] accounts = am.getAccountsByType(accountType());
            if (accounts.length == 0) {
                toast("No signed-in X account in this profile");
                return;
            }
            Account account = accounts[0];
            JSONObject json = new JSONObject();
            json.put("username", account.name);
            json.put("token", am.peekAuthToken(account, TOKEN_TYPE));
            json.put("secret", am.peekAuthToken(account, SECRET_TYPE));
            JSONObject userData = new JSONObject();
            for (String key : USER_DATA_KEYS) {
                String value = am.getUserData(account, key);
                if (value != null) userData.put(key, value);
            }
            json.put("userdata", userData);
            String out = json.toString(2);
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("x-login-token", out));
            text.setText(out);
            toast("Token for @" + account.name + " copied");
        } catch (Exception e) {
            toast("Export failed: " + e.getMessage());
        }
    }

    private void importToken() {
        try {
            String input = text.getText().toString().trim();
            if (input.isEmpty()) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0) {
                    CharSequence pasted = clip.getItemAt(0).coerceToText(this);
                    if (pasted != null) input = pasted.toString().trim();
                }
            }
            JSONObject json = new JSONObject(input);
            String username = json.optString("username");
            String token = json.optString("token");
            String secret = json.optString("secret");
            if (username.isEmpty() || token.isEmpty() || secret.isEmpty()) {
                toast("Missing username/token/secret");
                return;
            }
            Bundle userData = new Bundle();
            JSONObject data = json.optJSONObject("userdata");
            if (data != null) {
                Iterator<String> keys = data.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    userData.putString(key, data.optString(key));
                }
            }
            Account account = new Account(username, accountType());
            AccountManager am = AccountManager.get(this);
            boolean added = am.addAccountExplicitly(account, null, userData);
            if (!added) {
                for (String key : userData.keySet()) {
                    am.setUserData(account, key, userData.getString(key));
                }
            }
            am.setAuthToken(account, TOKEN_TYPE, token);
            am.setAuthToken(account, SECRET_TYPE, secret);
            text.setText("");
            toast("Imported @" + username + ". Close and reopen X.");
        } catch (Exception e) {
            toast("Import failed: " + e.getMessage());
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }
}

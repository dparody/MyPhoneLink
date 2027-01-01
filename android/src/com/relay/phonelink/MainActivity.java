package com.relay.phonelink;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final int TEXT = Color.rgb(25,37,57), BLUE = Color.rgb(38,75,199);
    private static final int MUTED = Color.rgb(82,96,122), PAPER = Color.rgb(241,244,250);
    private static final int CHOOSE_FOLDER=12, CHOOSE_FILES=13, SCAN=14, CAMERA=26;
    private static final AtomicBoolean installBusy = new AtomicBoolean();
    private static volatile MainActivity current;
    private static Intent pendingInstall;
    private final Map<String,Peer> peers = new LinkedHashMap<>();
    private final Map<String,Client> clients = new LinkedHashMap<>();
    private final Map<String,String> states = new LinkedHashMap<>();
    private final Map<String,TextView> labels = new LinkedHashMap<>();
    private SharedPreferences prefs;
    private PhoneData data;
    private String id;
    private volatile boolean visible;
    private boolean paused, pairing;
    private TextView fileStatus;
    private LinearLayout devices;
    private Button pauseButton;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        current = this;
        prefs = getSharedPreferences("relay",MODE_PRIVATE);
        id = prefs.getString("id","");
        if (id.isEmpty()) {
            id = UUID.randomUUID().toString();
            prefs.edit().putString("id",id).apply();
        }
        data = new PhoneData(this,prefs);
        try {
            JSONArray savedPeers = new JSONArray(prefs.getString("peers","[]"));
            for (int i=0;i<savedPeers.length();i++) {
                Peer peer = Peer.decode(savedPeers.getJSONObject(i));
                peers.put(peer.pin,peer);
            }
        } catch (Exception e) { notice("One or more saved PCs could not be read"); }
        buildUI();
        startConnections();
    }

    @Override protected void onStart() { super.onStart(); visible = true; }
    @Override protected void onResume() {
        super.onResume();
        visible = true;
        showInstallApproval();
        if (fileStatus != null) updateFiles();
    }
    @Override protected void onStop() { visible = false; super.onStop(); }
    @Override protected void onDestroy() {
        stopConnections();
        if (current == this) current = null;
        super.onDestroy();
    }
    boolean isVisible() { return visible; }

    private void buildUI() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(PAPER);
        LinearLayout page = column();
        page.setPadding(dp(22), dp(18), dp(22), dp(35));
        scroll.addView(page);
        setContentView(scroll);

        TextView wordmark = text("⇄",15,BLUE);
        wordmark.setLetterSpacing(.15f);
        wordmark.setTypeface(null,Typeface.BOLD);
        page.addView(wordmark);
        TextView title = text("MyPhoneLink",39,TEXT);
        title.setTypeface(null,Typeface.BOLD);
        add(page,title,3);
        add(page,text("Share with your Windows PCs over Wi-Fi.",15,MUTED),4);

        LinearLayout connection = card();
        add(page,connection,23);
        add(connection,text("Linked PCs",21,TEXT),0);
        devices = column();
        add(connection,devices,9);
        add(connection,button("Link a PC",true,v -> linkPC()),10);
        add(connection,button("Paste pairing code",false,v -> pairDialog()),4);
        pauseButton = button("Pause connections",false,v -> {
            paused = !paused;
            if (paused) stopConnections(); else startConnections();
            reflectConnections();
        });
        add(connection,pauseButton,4);
        reflectConnections();

        LinearLayout files = card();
        add(page,files,14);
        add(files,text("Files & folders",21,TEXT),0);
        fileStatus = text("",14,MUTED);
        add(files,fileStatus,6);
        updateFiles();
        add(files,button("Shared storage access",false,v -> requestStorageAccess()),8);
        add(files,button("Share files with linked PCs",false,v -> chooseFiles()),8);
        add(files,button("Allow a phone folder",false,v -> chooseFolder()),4);
        add(files,button("Manage shared files and folders",false,v -> manageShares()),4);

        LinearLayout permissions = card();
        add(page,permissions,14);
        add(permissions,text("Phone access",21,TEXT),0);
        add(permissions,text("Grant only the features you want to use from a linked PC.",14,MUTED),6);
        add(permissions,button("Photos & videos",false,v -> {
            if (Build.VERSION.SDK_INT >= 34) grant(21,Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
            else if (Build.VERSION.SDK_INT >= 33) grant(21,Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO);
            else grant(21,Manifest.permission.READ_EXTERNAL_STORAGE);
        }),8);
        add(permissions,button("Contacts",false,v -> grant(22,Manifest.permission.READ_CONTACTS,Manifest.permission.WRITE_CONTACTS)),4);
        add(permissions,button("SMS",false,v -> grant(23,Manifest.permission.READ_SMS,Manifest.permission.SEND_SMS)),4);
        add(permissions,button("Call history",false,v -> grant(24,Manifest.permission.READ_CALL_LOG)),4);
        add(permissions,button("Place calls",false,v -> grant(25,Manifest.permission.CALL_PHONE)),4);
        add(permissions,button("Allow app installs",false,v -> {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+getPackageName()))); }
            catch (Exception e) { notice("Android does not expose this setting on this phone"); }
        }),4);
    }

    private void linkPC() {
        if (pairing) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            scan();
        } else {
            grant(CAMERA,Manifest.permission.CAMERA);
        }
    }

    private void scan() { startActivityForResult(new Intent(this,ScanActivity.class),SCAN); }

    private void pairDialog() {
        if (pairing) return;
        EditText box = new EditText(this);
        box.setHint("Paste the pairing code");
        box.setSingleLine(false);
        box.setMinLines(2);
        box.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout wrapper = column();
        wrapper.setPadding(dp(22),0,dp(22),0);
        wrapper.addView(box);
        new AlertDialog.Builder(this).setTitle("Link a Windows PC")
                .setMessage("On the PC, open MyPhoneLink and select Add device. Paste the code shown there.")
                .setView(wrapper).setNegativeButton("Cancel",null)
                .setPositiveButton("Link",(dialog,which) -> pair(box.getText().toString().replaceAll("\\s+",""))).show();
    }

    private void pair(String code) {
        pairing = true;
        notice("Connecting to the PC…");
        new Thread(() -> {
            try {
                Peer peer = Peer.pair(code,id);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    pairing = false;
                    Client old = clients.remove(peer.pin);
                    if (old != null) old.stop();
                    peers.put(peer.pin,peer);
                    paused = false;
                    savePeers();
                    startConnections();
                    reflectConnections();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    pairing = false;
                    String message = e.getMessage();
                    String hint = e instanceof java.net.ConnectException || e instanceof java.net.SocketTimeoutException ||
                            e instanceof java.net.NoRouteToHostException
                            ? "Could not reach the PC. Check that both devices are on the same Wi-Fi, then allow MyPhoneLink through Windows Firewall on private networks."
                            : message == null ? "Could not pair. Generate a new code and try again." : message;
                    new AlertDialog.Builder(this).setTitle("Could not link the PC").setMessage(hint)
                            .setPositiveButton("OK",null).show();
                });
            }
        },"MyPhoneLink pairing").start();
    }

    private void savePeers() {
        JSONArray list = new JSONArray();
        try {
            for (Peer peer : peers.values()) list.put(peer.encode());
            prefs.edit().putString("peers",list.toString()).apply();
        } catch (Exception e) { notice("The PC could not be saved"); }
    }

    private void startConnections() {
        if (paused) return;
        for (Peer peer : peers.values()) if (!clients.containsKey(peer.pin)) {
            Client client = new Client(peer,this,data,id);
            clients.put(peer.pin,client);
            states.put(peer.pin,"Connecting…");
            client.start();
        }
        if (!peers.isEmpty()) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void stopConnections() {
        for (Client client : clients.values()) client.stop();
        clients.clear();
        states.clear();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    void peerState(Client client, String state) {
        runOnUiThread(() -> {
            if (clients.get(client.peer.pin) != client) return;
            states.put(client.peer.pin,state);
            TextView label = labels.get(client.peer.pin);
            if (label != null && !state.contentEquals(label.getText())) label.setText(state);
        });
    }

    private void reflectConnections() {
        labels.clear();
        devices.removeAllViews();
        if (peers.isEmpty()) devices.addView(text("No PCs are linked yet.",14,MUTED));
        for (Peer peer : peers.values()) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout description = column();
            description.addView(text(peer.name,16,TEXT));
            TextView status = text(paused ? "Paused" : states.getOrDefault(peer.pin,"Connecting…"),13,MUTED);
            labels.put(peer.pin,status);
            description.addView(status);
            row.addView(description,new LinearLayout.LayoutParams(0,-2,1));
            row.addView(button("Forget",false,v -> new AlertDialog.Builder(this).setTitle("Forget " + peer.name + "?")
                    .setMessage("You can link this PC again using a new code.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Forget",(d,w) -> {
                        Client client = clients.remove(peer.pin);
                        if (client != null) client.stop();
                        peers.remove(peer.pin);
                        states.remove(peer.pin);
                        if (peers.isEmpty()) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        savePeers();
                        reflectConnections();
                    }).show()));
            add(devices,row,4);
        }
        pauseButton.setVisibility(peers.isEmpty() ? View.GONE : View.VISIBLE);
        pauseButton.setText(paused ? "Resume connections" : "Pause connections");
    }

    private void grant(int code,String... permissions) {
        requestPermissions(permissions,code);
    }

    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(code,permissions,results);
        if (code == CAMERA) {
            if (results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) scan();
            else pairDialog();
            return;
        }
        boolean denied = java.util.Arrays.stream(results)
                .anyMatch(result -> result != android.content.pm.PackageManager.PERMISSION_GRANTED);
        if (denied && code != 21) {
            String message = code==23 || code==24 ?
                    "Some Android installers restrict SMS and call history permissions. Manage them in Android app settings." :
                    "You can manage permissions in Android app settings.";
            new AlertDialog.Builder(this).setTitle("Permission unavailable").setMessage(message)
                    .setNegativeButton("Close",null).setPositiveButton("App settings",(d,w) ->
                            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())))).show();
        }
    }

    private void requestStorageAccess() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            notice("Android does not expose this setting on this phone");
        }
    }

    private void chooseFiles() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent,CHOOSE_FILES);
    }

    private void chooseFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION |
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        intent.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Pictures"));
        startActivityForResult(intent,CHOOSE_FOLDER);
    }

    private void updateFiles() {
        long count = getContentResolver().getPersistedUriPermissions().stream()
                .filter(grant -> grant.isWritePermission() && android.provider.DocumentsContract.isTreeUri(grant.getUri())).count();
        int shared = data.offeredCount();
        fileStatus.setText(String.format(Locale.getDefault(),"%d shared %s · %d destination %s",shared,
                shared==1 ? "file" : "files",count,count==1 ? "folder" : "folders"));
    }

    private void manageShares() {
        ArrayList<CharSequence> actions = new ArrayList<>();
        ArrayList<Runnable> callbacks = new ArrayList<>();
        actions.add("Stop sharing selected files");
        callbacks.add(() -> { data.clearOffers(); updateFiles(); });
        for (var grant : getContentResolver().getPersistedUriPermissions()) {
            Uri uri = grant.getUri();
            if (grant.isWritePermission() && android.provider.DocumentsContract.isTreeUri(uri)) {
                actions.add("Remove " + android.provider.DocumentsContract.getTreeDocumentId(uri));
                callbacks.add(() -> {
                    getContentResolver().releasePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    updateFiles();
                });
            }
        }
        new AlertDialog.Builder(this).setTitle("Manage phone access").setItems(actions.toArray(new CharSequence[0]),(d,i) -> callbacks.get(i).run())
                .setNegativeButton("Close",null).show();
    }

    @Override protected void onActivityResult(int request,int result,Intent payload) {
        super.onActivityResult(request,result,payload);
        if (result != RESULT_OK || payload == null) return;
        if (request == SCAN) {
            String code = payload.getStringExtra("code");
            if (payload.getBooleanExtra(ScanActivity.PASTE_REQUEST, false)) pairDialog();
            else if (code != null) pair(code);
            return;
        }
        try {
            if (request == CHOOSE_FOLDER && payload.getData() != null) {
                int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                getContentResolver().takePersistableUriPermission(payload.getData(),payload.getFlags() & flags);
            } else if (request == CHOOSE_FILES) {
                if (payload.getClipData() != null) {
                    for (int i=0;i<payload.getClipData().getItemCount() && data.offeredCount()<64;i++)
                        offerFile(payload.getClipData().getItemAt(i).getUri());
                } else if (payload.getData() != null && data.offeredCount()<64) offerFile(payload.getData());
            }
            updateFiles();
        } catch (Exception e) { notice("Android could not grant access to one of the selected locations"); }
    }

    private void offerFile(Uri uri) {
        getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        data.offer(uri);
    }

    void placeCall(String number) throws Exception {
        CompletableFuture<Void> result = new CompletableFuture<>();
        runOnUiThread(() -> {
            try {
                if (!visible) throw new IOException("Open MyPhoneLink on the phone before placing calls");
                startActivity(new Intent(Intent.ACTION_CALL,Uri.fromParts("tel",number,null)));
                result.complete(null);
            } catch (Exception e) { result.completeExceptionally(e); }
        });
        result.get(10,TimeUnit.SECONDS);
    }

    boolean beginInstall() { return installBusy.compareAndSet(false,true); }
    void endInstall() { installBusy.set(false); }
    static void endInstallResult() { installBusy.set(false); }
    static void installApproval(Intent approval) {
        pendingInstall = approval;
        if (current != null && current.visible) current.showInstallApproval();
    }

    private void showInstallApproval() {
        if (pendingInstall == null) return;
        Intent approval = pendingInstall;
        try {
            startActivity(approval);
            pendingInstall = null;
        } catch (Exception e) {
            pendingInstall = null;
            endInstall();
            notice("Android could not show the install confirmation");
        }
    }

    private void notice(String message) { Toast.makeText(this,message,Toast.LENGTH_LONG).show(); }
    private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private void add(LinearLayout parent,View child,int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2);
        params.topMargin = dp(gap);
        parent.addView(child,params);
    }

    private TextView text(String value,int size,int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private GradientDrawable surface(int color,int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private LinearLayout card() {
        LinearLayout view = column();
        view.setPadding(dp(16),dp(16),dp(16),dp(16));
        view.setBackground(surface(Color.WHITE,19));
        return view;
    }

    private Button button(String label,boolean primary,View.OnClickListener click) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(primary ? Color.WHITE : BLUE);
        int color = primary ? BLUE : Color.rgb(233,239,254);
        button.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x24264BC7),surface(color,12),null));
        button.setMinHeight(dp(48));
        button.setPadding(dp(12),dp(7),dp(12),dp(7));
        button.setOnClickListener(click);
        return button;
    }
}

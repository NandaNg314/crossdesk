package cn.crossdesk.mobile;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

/**
 * Invisible 1dp IME proxy with a pass-through commit engine: the local Editable only keeps the
 * current uncommitted composing pinyin, while any confirmed text is sent to the remote host
 * immediately and the local buffer is cleared (zero hidden-buffer drift, no IME flicker).
 */
@android.annotation.SuppressLint("ViewConstructor")
final class RemoteKeyboardInput extends EditText {
    interface Sender {
        boolean edit(int deletions, String text);
        void key(int code);
        default boolean paste(String text) { return edit(0, text); }
    }

    private static final long STUCK_BATCH_TIMEOUT_MS = 65L;

    private final Sender sender;
    private final Handler main = new Handler(Looper.getMainLooper());
    private String sent = "";
    private String committed = "";
    private String rejectedText = "";
    private boolean accepting, resetting, enterPending, imeRestartPosted;
    private int batches, generation, inputCallDepth;
    private int suppressedUnicodeUpKey = KeyEvent.KEYCODE_UNKNOWN;
    private boolean suppressUnknownUnicodeUp;
    private final Runnable synchronize = this::flush;
    private final Runnable batchWatchdog = () -> {
        if (batches > 0) {
            // Recover from OEM Chinese IMEs that omit matching endBatchEdit() calls.
            batches = 0;
            flush();
        }
    };

    private void flush() {
        synchronize();
    }

    RemoteKeyboardInput(Context context, Sender sender) {
        super(context);
        this.sender = sender;
        setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_ACTION_NONE);
        setMaxLines(1);
        setHorizontallyScrolling(true);
        // Invisible 1dp proxy: keep alpha slightly above 0 so OEM ROMs still grant focus + show IME.
        setAlpha(0.01f);
        setBackground(null);
        setCursorVisible(false);
        setTextColor(Color.TRANSPARENT);
        setHighlightColor(Color.TRANSPARENT);
        setHint(null);
        setPadding(0, 0, 0, 0);
        setClickable(false);
        setLongClickable(false);
        setTextIsSelectable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        android.view.ActionMode.Callback blockActionMode = new android.view.ActionMode.Callback() {
            @Override public boolean onCreateActionMode(android.view.ActionMode mode, android.view.Menu menu) { return false; }
            @Override public boolean onPrepareActionMode(android.view.ActionMode mode, android.view.Menu menu) { return false; }
            @Override public boolean onActionItemClicked(android.view.ActionMode mode, android.view.MenuItem item) { return false; }
            @Override public void onDestroyActionMode(android.view.ActionMode mode) { }
        };
        setCustomSelectionActionModeCallback(blockActionMode);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            setCustomInsertionActionModeCallback(blockActionMode);
        }
        setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
        addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { }
            public void afterTextChanged(Editable value) {
                if (resetting || !accepting || inputCallDepth > 0) return;
                Editable current = getText();
                if (batches == 0 && !composing() && current != null && current.length() > 0) {
                    drainEditableAsCommitted();
                }
            }
        });
    }

    @Override public boolean onTextContextMenuItem(int id) {
        if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) {
            String clip = readClipboardText();
            if (clip != null && !clip.isEmpty()) performPaste(clip);
            return true;
        }
        if (id == android.R.id.cut || id == android.R.id.copy) {
            return true;
        }
        return super.onTextContextMenuItem(id);
    }

    private String readClipboardText() {
        try {
            ClipboardManager clipboard = getContext().getSystemService(ClipboardManager.class);
            if (clipboard == null) return "";
            ClipData clip = clipboard.getPrimaryClip();
            if (clip == null) return "";
            for (int i = 0; i < clip.getItemCount(); i++) {
                CharSequence item = clip.getItemAt(i).coerceToText(getContext());
                if (item != null && item.length() > 0) return item.toString();
            }
        } catch (RuntimeException ignored) { }
        return "";
    }

    boolean sendPasteFromButton(String text) {
        return performPaste(text);
    }

    private boolean performPaste(String text) {
        if (!accepting || text == null || text.isEmpty()) return false;
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        if (composing()) dropComposition();
        if (!finishEdit()) return false;
        if (!sender.paste(text)) return false;
        clearBufferSilently();
        syncEmptySelection();
        return true;
    }

    static boolean looksLikePaste(CharSequence text) {
        if (text == null) return false;
        int len = text.length();
        if (len >= 16) return true;
        if (len < 8) return false;
        if (text.toString().contains("://")) return true;
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r' || c == ' ' || c == '\t') return true;
        }
        return false;
    }

    void applyTheme(boolean dark, MobileUi ui) {
        // The 1dp proxy stays completely invisible; never draw a visible field background or hint.
        setTextColor(Color.TRANSPARENT);
        setHintTextColor(Color.TRANSPARENT);
        setHighlightColor(Color.TRANSPARENT);
        setHint(null);
        setBackground(null);
        setPadding(0, 0, 0, 0);
    }

    void start() {
        boolean wasAccepting = accepting;
        accepting = true;
        rejectedText = "";
        setFocusable(true);
        setFocusableInTouchMode(true);
        boolean focused = hasFocus() || requestFocus();
        if (focused && !wasAccepting) {
            InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
            if (imm != null) imm.restartInput(this);
        }
    }

    void focusAndShowIme() {
        boolean wasAccepting = accepting;
        accepting = true;
        rejectedText = "";
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        setFocusable(true);
        setFocusableInTouchMode(true);
        boolean focused = hasFocus() || requestFocus();
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (focused && imm != null) {
            if (!wasAccepting) imm.restartInput(this);
            boolean shown = imm.showSoftInput(this, 0);
            if (!shown || !hasWindowFocus()) {
                post(() -> {
                    if (accepting && hasFocus()) {
                        InputMethodManager m = getContext().getSystemService(InputMethodManager.class);
                        if (m != null) m.showSoftInput(this, 0);
                    }
                });
            }
        }
    }

    // Keep focus while replacing the IME, but reject its late edits without restarting it.
    void pause() {
        main.removeCallbacks(batchWatchdog);
        batches = 0;
        if (accepting) {
            finishEdit();
            accepting = false;
        }
        generation++;
        clearBufferSilently();
    }

    void stop() {
        pause();
        clearFocus();
    }

    boolean isAcceptingInput() { return accepting; }
    boolean isAccepting() { return accepting; }
    boolean hasPendingComposition() { return batches>0||composing(); }
    boolean prepareRemoteKey() {
        // Finish a queued local edit before the first remote key. Avoid restarting
        // the Android input connection on every stroke of a remote composition.
        if (hasPendingComposition()) return false;
        return (sent.isEmpty() && length() == 0 && !enterPending) || prepareShortcut();
    }
    boolean prepareShortcut() {
        if (!accepting) return true;
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        if (composing()) {
            // Cancel uncommitted pinyin instead of leaking raw letters to the remote.
            dropComposition();
        }
        if (!finishEdit()) return false;
        resetContext();
        return true;
    }

    private boolean finishEdit() {
        if (!synchronize()) {
            enterPending = false;
            return false;
        }
        if (enterPending) {
            enterPending = false;
            sender.key(13);
        }
        return true;
    }

    void finishInputContext() {
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        if (accepting) {
            finishEdit();
            if (!hasFocus()) requestFocus();
        }
        resetContext();
    }

    /**
     * Flush committed text without clearing the local buffer or restarting the active
     * InputConnection, so IME caches stay in sync.
     */
    void flushForDirectSend() {
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        if (!accepting) return;
        if (composing()) dropComposition();
        finishEdit();
    }

    /** Commits literal quick-bar text straight through to the remote host. */
    boolean sendLiteralText(String text) {
        if (text == null || text.isEmpty()) return true;
        if (!accepting) return false;
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        if (composing()) dropComposition();
        if (!finishEdit()) return false;
        boolean ok = commitDirectText(text);
        syncEmptySelection();
        return ok;
    }

    /** Removes an unfinished composition without sending its raw pinyin letters. */
    private void dropComposition() {
        Editable value = getText();
        if (value == null) return;
        boolean wasComposing = composing();
        BaseInputConnection.removeComposingSpans(value);
        boolean changed = value.length() > 0;
        if (changed) {
            resetting = true;
            try {
                value.clear();
                setSelection(0);
            } finally {
                resetting = false;
            }
        }
        if (wasComposing || changed) {
            generation++;
            main.removeCallbacks(batchWatchdog);
            scheduleImeRestart();
        }
    }

    /** Re-binds the system IME after we dropped/replaced local composing text out-of-band. */
    private void scheduleImeRestart() {
        if (imeRestartPosted) return;
        imeRestartPosted = true;
        main.post(() -> {
            imeRestartPosted = false;
            if (!accepting || !hasFocus()) return;
            InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
            if (imm != null) imm.restartInput(this);
        });
    }

    private void syncEmptySelection() {
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm != null && hasFocus()) imm.updateSelection(this, 0, 0, -1, -1);
    }

    private boolean commitDirectText(String text) {
        if (!accepting || text == null || text.isEmpty()) return false;
        if (text.equals("\n") || text.equals("\r\n")) {
            sender.key(13);
            return true;
        }
        if (text.length() > 16 * 1024
                || text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 16 * 1024) {
            return sender.paste(text);
        }
        if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
            String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
            String[] parts = normalized.split("\n", -1);
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) sender.key(13);
                String part = parts[i];
                if (!part.isEmpty() && !sender.edit(0, part)) return false;
            }
            return true;
        }
        return sender.edit(0, text);
    }

    private void drainEditableAsCommitted() {
        Editable value = getText();
        if (value == null || value.length() == 0) return;
        String text = value.toString();
        clearBufferSilently();
        commitDirectText(text);
        syncEmptySelection();
    }

    void clearPendingInput() {
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        resetContext();
    }

    void resetRejectedText() {
        rejectedText = "";
    }

    void triggerEnter() {
        if (!accepting) start();
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        if (composing()) dropComposition();
        final boolean flushed = finishEdit();
        if (!flushed) enterPending = false;
        resetContext();
        if (flushed) sender.key(13);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        // 1dp proxy must never intercept touches; the tab bar handles all interaction.
        return false;
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    private boolean hasBufferedState() {
        return length() > 0 || composing() || batches > 0;
    }

    private void clearBufferSilently() {
        batches = 0;
        rejectedText = "";
        suppressedUnicodeUpKey = KeyEvent.KEYCODE_UNKNOWN;
        suppressUnknownUnicodeUp = false;
        main.removeCallbacks(synchronize);
        main.removeCallbacks(batchWatchdog);
        resetting = true;
        enterPending = false;
        sent = committed = "";
        Editable value = getText();
        if (value != null) {
            BaseInputConnection.removeComposingSpans(value);
            if (value.length() > 0) {
                value.clear();
                setSelection(0);
            }
        }
        resetting = false;
    }

    /** Clears only the local Editable/composing span while preserving batch state and its watchdog. */
    private void clearEditableOnly() {
        resetting = true;
        try {
            Editable value = getText();
            if (value != null) {
                BaseInputConnection.removeComposingSpans(value);
                if (value.length() > 0) {
                    value.clear();
                    setSelection(0);
                }
            }
        } finally {
            resetting = false;
        }
    }

    private void resetContext() {
        if (!accepting) {
            generation++;
            clearBufferSilently();
            return;
        }
        if (!hasBufferedState()) {
            batches = 0;
            main.removeCallbacks(synchronize);
            main.removeCallbacks(batchWatchdog);
            return;
        }
        // Clear the local buffer and ask the IME to resync without pre-incrementing generation,
        // avoiding a dead window where commitText/sendKeyEvent is dropped before restart finishes.
        clearBufferSilently();
        if (hasFocus()) {
            InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
            if (imm != null) imm.restartInput(this);
        }
    }

    private void schedule() {
        if (!resetting && accepting) {
            main.removeCallbacks(synchronize);
            main.post(synchronize);
        }
    }

    private boolean composing() {
        Editable value = getText();
        return value != null && BaseInputConnection.getComposingSpanStart(value) >= 0;
    }

    private boolean synchronize() {
        if (resetting || !accepting) return false;
        Editable value = getText();
        if (value == null) return false;
        boolean complete = batches == 0 && !composing();
        if (complete && value.length() > 0) {
            drainEditableAsCommitted();
        }
        return complete;
    }

    @Override public boolean onKeyPreIme(int keyCode, KeyEvent event) {
        return super.onKeyPreIme(keyCode, event);
    }

    static String extractDirectUnicodeText(KeyEvent event) {
        if (event == null) return null;
        int action = event.getAction();
        if (action == KeyEvent.ACTION_MULTIPLE) {
            String chars = event.getCharacters();
            return (chars != null && !chars.isEmpty()) ? chars : null;
        }
        if (action == KeyEvent.ACTION_DOWN) {
            String chars = event.getCharacters();
            if (chars != null && !chars.isEmpty()) {
                return chars;
            }
            int raw = event.getUnicodeChar();
            if ((raw & android.view.KeyCharacterMap.COMBINING_ACCENT) != 0) return null;
            int cp = raw & android.view.KeyCharacterMap.COMBINING_ACCENT_MASK;
            if (cp >= 0x80 && Character.isValidCodePoint(cp) && !Character.isISOControl(cp)) {
                return new String(Character.toChars(cp));
            }
        }
        return null;
    }

    private boolean consumeSuppressedUnicodeUp(KeyEvent event) {
        if (event == null || event.getAction() != KeyEvent.ACTION_UP) return false;
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_UNKNOWN && suppressUnknownUnicodeUp) {
            suppressUnknownUnicodeUp = false;
            return true;
        }
        if (code != KeyEvent.KEYCODE_UNKNOWN && code == suppressedUnicodeUpKey) {
            suppressedUnicodeUpKey = KeyEvent.KEYCODE_UNKNOWN;
            return true;
        }
        return false;
    }

    private void sendDirectUnicodeText(String text, KeyEvent sourceEvent) {
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        if (composing()) dropComposition();
        else drainEditableAsCommitted();
        commitDirectText(text);
        syncEmptySelection();
        // Suppress the matching key-up even when the commit was rejected so the IME
        // cannot replay the same character through ACTION_UP.
        if (sourceEvent != null && sourceEvent.getAction() == KeyEvent.ACTION_DOWN) {
            int code = sourceEvent.getKeyCode();
            if (code == KeyEvent.KEYCODE_UNKNOWN) {
                suppressUnknownUnicodeUp = true;
            } else {
                suppressedUnicodeUpKey = code;
            }
        }
    }

    @Override public boolean onKeyDown(int code, KeyEvent event) {
        if (accepting && (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            triggerEnter();
            return true;
        }
        if (accepting && code == KeyEvent.KEYCODE_DEL && length() == 0) {
            sender.key(8);
            return true;
        }
        if (accepting) {
            String direct = extractDirectUnicodeText(event);
            if (direct != null) {
                sendDirectUnicodeText(direct, event);
                return true;
            }
        }
        return super.onKeyDown(code, event);
    }

    @Override public boolean onKeyMultiple(int keyCode, int repeatCount, KeyEvent event) {
        if (accepting) {
            String direct = extractDirectUnicodeText(event);
            if (direct != null) {
                sendDirectUnicodeText(direct, event);
                return true;
            }
        }
        return super.onKeyMultiple(keyCode, repeatCount, event);
    }

    @Override public boolean onKeyUp(int code, KeyEvent event) {
        if (accepting && (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_DEL)) {
            return true;
        }
        if (accepting && consumeSuppressedUnicodeUp(event)) {
            return true;
        }
        return super.onKeyUp(code, event);
    }

    @Override public InputConnection onCreateInputConnection(EditorInfo info) {
        InputConnection base = super.onCreateInputConnection(info);
        if (base == null) return null;
        int revision = ++generation;
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        if (Build.VERSION.SDK_INT >= 33) {
            return new Api33RemoteInputConnection(base, this, revision);
        }
        return new BaseRemoteInputConnection(base, this, revision);
    }

    private static class BaseRemoteInputConnection extends InputConnectionWrapper {
        final RemoteKeyboardInput owner;
        final int revision;

        BaseRemoteInputConnection(InputConnection target, RemoteKeyboardInput owner, int revision) {
            super(target, false);
            this.owner = owner;
            this.revision = revision;
        }

        boolean active() { return owner.accepting && owner.generation == revision; }

        @Override public boolean beginBatchEdit() {
            if (!active()) return false;
            owner.batches++;
            owner.main.removeCallbacks(owner.batchWatchdog);
            owner.main.postDelayed(owner.batchWatchdog, STUCK_BATCH_TIMEOUT_MS);
            return super.beginBatchEdit();
        }

        @Override public boolean endBatchEdit() {
            if (!active()) return false;
            boolean result = super.endBatchEdit();
            owner.batches = Math.max(0, owner.batches - 1);
            if (owner.batches == 0) owner.main.removeCallbacks(owner.batchWatchdog);
            owner.schedule();
            return result;
        }

        @Override public boolean setComposingText(CharSequence text, int cursor) {
            if (!active()) return false;
            owner.inputCallDepth++;
            try {
                return super.setComposingText(text, cursor);
            } finally {
                owner.inputCallDepth = Math.max(0, owner.inputCallDepth - 1);
            }
        }

        @Override public boolean setComposingRegion(int start, int end) {
            if (!active()) return false;
            owner.inputCallDepth++;
            try {
                return super.setComposingRegion(start, end);
            } finally {
                owner.inputCallDepth = Math.max(0, owner.inputCallDepth - 1);
            }
        }

        @Override public boolean commitText(CharSequence text, int cursor) {
            if (!active()) return false;
            owner.clearEditableOnly();
            boolean ok = true;
            if (text != null && text.length() > 0) {
                ok = owner.commitDirectText(text.toString());
            }
            owner.syncEmptySelection();
            return ok;
        }

        @Override public boolean finishComposingText() {
            if (!active()) return false;
            boolean res = super.finishComposingText();
            owner.drainEditableAsCommitted();
            return res;
        }

        @Override public boolean deleteSurroundingText(int before, int after) {
            if (!active()) return false;
            if (!owner.composing() && owner.length() == 0 && before > 0 && after == 0) {
                for (int i = 0; i < Math.min(before, 2048); i++) owner.sender.key(8);
                return true;
            }
            return super.deleteSurroundingText(before, after);
        }

        @Override public boolean deleteSurroundingTextInCodePoints(int before, int after) {
            if (!active()) return false;
            if (!owner.composing() && owner.length() == 0 && before > 0 && after == 0) {
                for (int i = 0; i < Math.min(before, 2048); i++) owner.sender.key(8);
                return true;
            }
            return super.deleteSurroundingTextInCodePoints(before, after);
        }

        @Override public boolean performEditorAction(int action) {
            if (!active()) return false;
            owner.triggerEnter();
            return true;
        }

        @Override public boolean sendKeyEvent(KeyEvent event) {
            if (!active()) return false;
            if (owner.consumeSuppressedUnicodeUp(event)) {
                return true;
            }
            String direct = extractDirectUnicodeText(event);
            if (direct != null) {
                owner.sendDirectUnicodeText(direct, event);
                return true;
            }
            if (event != null) {
                int code = event.getKeyCode();
                int action = event.getAction();
                if (code == KeyEvent.KEYCODE_DEL && !owner.composing() && owner.length() == 0) {
                    if (action == KeyEvent.ACTION_DOWN) owner.sender.key(8);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    if (action == KeyEvent.ACTION_DOWN) {
                        owner.batches = 0;
                        owner.main.removeCallbacks(owner.batchWatchdog);
                        if (owner.composing()) owner.dropComposition();
                        else owner.drainEditableAsCommitted();
                        owner.sender.key(13);
                    }
                    return true;
                }
            }
            return super.sendKeyEvent(event);
        }

        @Override public boolean setSelection(int start, int end) {
            return active() && super.setSelection(start, end);
        }

        @Override public void closeConnection() {
            owner.main.removeCallbacks(owner.batchWatchdog);
            owner.batches = 0;
            if (active()) {
                owner.clearBufferSilently();
                super.closeConnection();
            }
        }
    }

    @android.annotation.SuppressLint("NewApi")
    @android.annotation.TargetApi(33)
    private static final class Api33RemoteInputConnection extends BaseRemoteInputConnection {
        Api33RemoteInputConnection(InputConnection target, RemoteKeyboardInput owner, int revision) {
            super(target, owner, revision);
        }

        @Override public boolean commitText(CharSequence text, int cursor, android.view.inputmethod.TextAttribute attributes) {
            return commitText(text, cursor);
        }

        @Override public boolean setComposingText(CharSequence text, int cursor, android.view.inputmethod.TextAttribute attributes) {
            if (!active()) return false;
            owner.inputCallDepth++;
            try {
                return super.setComposingText(text, cursor, attributes);
            } finally {
                owner.inputCallDepth = Math.max(0, owner.inputCallDepth - 1);
            }
        }

        @Override public boolean setComposingRegion(int start, int end, android.view.inputmethod.TextAttribute attributes) {
            if (!active()) return false;
            owner.inputCallDepth++;
            try {
                return super.setComposingRegion(start, end, attributes);
            } finally {
                owner.inputCallDepth = Math.max(0, owner.inputCallDepth - 1);
            }
        }

        @Override public boolean replaceText(int start, int end, CharSequence text, int cursor, android.view.inputmethod.TextAttribute attributes) {
            if (!active()) return false;
            if (start == 0 && end == owner.length() && !owner.composing()) {
                owner.clearEditableOnly();
                boolean ok = true;
                if (text != null && text.length() > 0) {
                    ok = owner.commitDirectText(text.toString());
                }
                owner.syncEmptySelection();
                return ok;
            }
            boolean res;
            owner.inputCallDepth++;
            try {
                res = super.replaceText(start, end, text, cursor, attributes);
            } finally {
                owner.inputCallDepth = Math.max(0, owner.inputCallDepth - 1);
            }
            if (res && !owner.composing() && owner.length() > 0) {
                owner.drainEditableAsCommitted();
            }
            return res;
        }
    }
}

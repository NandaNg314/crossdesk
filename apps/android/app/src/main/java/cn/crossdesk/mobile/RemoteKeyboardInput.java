package cn.crossdesk.mobile;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.icu.text.BreakIterator;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import java.util.ArrayList;
import java.util.List;

/**
 * Live visible IME input bar that keeps Chinese Pinyin/9-key/voice candidates, paired punctuation,
 * and auto-corrections local until committed, then streams UTF-8 text deltas to the remote host.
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
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private String sent = "";
    private String committed = "";
    private String rejectedText = "";
    private boolean accepting, resetting, enterPending, imeRestartPosted;
    private int batches, generation;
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
        flushInternal();
    }

    private boolean flushInternal() {
        if (!accepting || batches > 0) return false;
        final boolean hadEnter = enterPending;
        if (!finishEdit()) return false;
        if (hadEnter || sent.length() > 128 || sent.indexOf('\n') >= 0) {
            resetContext();
        } else if (!composing() && batches == 0 && !sent.isEmpty()) {
            char tail = sent.charAt(sent.length() - 1);
            if (sent.length() >= 32 || tail == '。' || tail == '！' || tail == '？' || tail == '；') {
                clearBufferSilently();
                InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
                if (imm != null) imm.updateSelection(this, 0, 0, -1, -1);
            }
        }
        return true;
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
        setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        setTextSize(13.5f);
        setCursorVisible(true);
        setLongClickable(false);
        setTextIsSelectable(false);
        android.view.ActionMode.Callback blockActionMode = new android.view.ActionMode.Callback() {
            @Override public boolean onCreateActionMode(android.view.ActionMode mode, android.view.Menu menu) { return false; }
            @Override public boolean onPrepareActionMode(android.view.ActionMode mode, android.view.Menu menu) { return false; }
            @Override public boolean onActionItemClicked(android.view.ActionMode mode, android.view.MenuItem item) { return false; }
            @Override public void onDestroyActionMode(android.view.ActionMode mode) { }
        };
        setCustomSelectionActionModeCallback(blockActionMode);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            setCustomInsertionActionModeCallback(blockActionMode);
        }
        setHint(L10n.tr("点击此处唤起输入法，支持中文词组、标点与语音直接上屏…"));
        setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
        addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) { }
            public void afterTextChanged(Editable value) { schedule(); }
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

    private boolean performPaste(String text) {
        if (!accepting || text == null || text.isEmpty()) return false;
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        if (composing()) dropComposition();
        if (!finishEdit()) return false;
        if (!sender.paste(text)) return false;
        clearBufferSilently();
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm != null) imm.updateSelection(this, 0, 0, -1, -1);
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
        setTextColor(dark ? 0xFFF5F5F7 : 0xFF1D1D1F);
        setHintTextColor(dark ? 0xFF8E939E : 0xFF7A7F89);
        android.graphics.drawable.GradientDrawable bg = ui.background(dark ? 0xFF23262F : 0xFFFFFFFF, 8);
        bg.setStroke(Math.max(1, ui.dp(1f)), dark ? 0x2AFFFFFF : 0x1F000000);
        setBackground(bg);
        setPadding(ui.dp(10), 0, ui.dp(10), 0);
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
        requestFocus();
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm != null) {
            if (!wasAccepting) imm.restartInput(this);
            imm.showSoftInput(this, 0);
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
     * InputConnection, so IME caches stay in sync with the visible input bar.
     */
    void flushForDirectSend() {
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        if (!accepting) return;
        if (composing()) dropComposition();
        finishEdit();
    }

    /** Commits literal quick-bar text through the same ordered diff path as normal typing. */
    boolean sendLiteralText(String text) {
        if (text == null || text.isEmpty()) return true;
        if (!accepting) return false;
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        if (composing()) dropComposition();
        if (!finishEdit()) return false;
        return appendCommittedText(text);
    }


    /** Removes an unfinished composition without sending its raw pinyin letters. */
    private void dropComposition() {
        Editable value = getText();
        if (value == null) return;
        boolean wasComposing = composing();
        BaseInputConnection.removeComposingSpans(value);
        boolean changed = !value.toString().equals(committed);
        if (changed) {
            resetting = true;
            try {
                value.clear();
                if (!committed.isEmpty()) value.append(committed);
                setSelection(value.length());
            } finally {
                resetting = false;
            }
        }
        if (wasComposing || changed) scheduleImeRestart();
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

    /** Appends committed text to the local buffer and flushes it through synchronize(). */
    private boolean appendCommittedText(String text) {
        if (text == null || text.isEmpty()) return true;
        Editable value = getText();
        if (value == null) return false;
        resetting = true;
        try {
            if (value.length() < committed.length() || !value.toString().startsWith(committed)) {
                value.clear();
                if (!committed.isEmpty()) value.append(committed);
            }
            value.append(text);
            setSelection(value.length());
            committed = value.toString();
        } finally {
            resetting = false;
        }
        return flushInternal();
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

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        // Bypass EditText's selection/insertion handle and floating Paste bubble;
        // always keep the caret at the end so tapping the bar never triggers mid-text diff deletes.
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            focusAndShowIme();
            int len = length();
            if (!composing() && (getSelectionStart() != len || getSelectionEnd() != len)) {
                setSelection(len);
            }
            performClick();
            return true;
        }
        return true;
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    private boolean hasBufferedState() {
        return length() > 0 || !sent.isEmpty() || !committed.isEmpty() || enterPending || composing();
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

    private void resetContext() {
        if (!accepting) {
            generation++;
            clearBufferSilently();
            return;
        }
        if (!rejectedText.isEmpty() && rejectedText.equals(committed)) {
            // Never discard visible text that has not reached the remote yet.
            batches = 0;
            main.removeCallbacks(synchronize);
            main.removeCallbacks(batchWatchdog);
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
            // Flush committed text/punctuation on the next UI frame so it never reorders behind
            // immediate punctuation key events or Enter.
            main.post(synchronize);
        }
    }

    private boolean composing() {
        Editable value = getText();
        return value != null && BaseInputConnection.getComposingSpanStart(value) >= 0;
    }

    private boolean afterImeEdit(boolean applied) {
        if (applied) {
            if (!composing()) {
                Editable value = getText();
                committed = value == null ? "" : value.toString();
            }
            schedule();
        }
        return applied;
    }

    private static List<String> characters(String text) {
        BreakIterator iterator = BreakIterator.getCharacterInstance();
        iterator.setText(text);
        List<String> result = new ArrayList<>();
        int start = iterator.first();
        for (int end = iterator.next(); end != BreakIterator.DONE; start = end, end = iterator.next()) {
            result.add(text.substring(start, end));
        }
        return result;
    }

    private boolean synchronize() {
        if (resetting) return false;
        Editable value = getText();
        if (value == null) return false;
        int len = value.length();
        int markedStart = BaseInputConnection.getComposingSpanStart(value);
        boolean complete = batches == 0 && markedStart < 0;
        if (complete) {
            committed = value.toString();
        } else if (batches == 0 && markedStart > committed.length()) {
            markedStart = Math.min(markedStart, len);
            if (markedStart <= len && markedStart > committed.length()) {
                String prefix = value.subSequence(0, markedStart).toString();
                if (prefix.startsWith(committed)) committed = prefix;
            }
        }
        String current = committed;
        if (current.equals(sent)) {
            rejectedText = "";
            return complete;
        }
        if (current.equals(rejectedText)) return false;
        List<String> old = characters(sent), next = characters(current);
        int prefix = 0, offset = 0;
        while (prefix < old.size() && prefix < next.size() && old.get(prefix).equals(next.get(prefix))) {
            offset += next.get(prefix).length();
            prefix++;
        }
        offset = Math.min(offset, current.length());
        if (!sender.edit(old.size() - prefix, current.substring(offset))) {
            // Keep the user's visible text; only retry after it changes or the connection resets.
            // A rejected edit must not leave a queued Enter to fire later out of order.
            rejectedText = current;
            enterPending = false;
            return false;
        }
        rejectedText = "";
        sent = current;
        return complete;
    }

    private void enter() {
        if (!accepting) return;
        batches = 0;
        main.removeCallbacks(batchWatchdog);
        if (composing()) dropComposition();
        enterPending = true;
        schedule();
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
        // Flush already committed text first so punctuation keeps exact IME order.
        final boolean flushed = finishEdit();
        if (flushed) appendCommittedText(text);
        // Suppress the matching key-up even when the flush was rejected so the IME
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
            enter();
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
        if (android.os.Build.VERSION.SDK_INT >= 33) {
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
            return active() && owner.afterImeEdit(super.setComposingText(text, cursor));
        }

        @Override public boolean setComposingRegion(int start, int end) {
            return active() && owner.afterImeEdit(super.setComposingRegion(start, end));
        }

        @Override public boolean commitText(CharSequence text, int cursor) {
            if (!active()) return false;
            if (looksLikePaste(text)) return owner.performPaste(text.toString());
            return owner.afterImeEdit(super.commitText(text, cursor));
        }

        @Override public boolean finishComposingText() {
            return active() && owner.afterImeEdit(super.finishComposingText());
        }

        @Override public boolean deleteSurroundingText(int before, int after) {
            if (!active()) return false;
            if (owner.length() == 0 && before > 0 && after == 0) {
                for (int i = 0; i < Math.min(before, 2048); i++) owner.sender.key(8);
                return true;
            }
            return owner.afterImeEdit(super.deleteSurroundingText(before, after));
        }

        @Override public boolean deleteSurroundingTextInCodePoints(int before, int after) {
            if (!active()) return false;
            if (owner.length() == 0 && before > 0 && after == 0) {
                for (int i = 0; i < Math.min(before, 2048); i++) owner.sender.key(8);
                return true;
            }
            return owner.afterImeEdit(super.deleteSurroundingTextInCodePoints(before, after));
        }

        @Override public boolean performEditorAction(int action) {
            if (!active()) return false;
            owner.enter();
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
            return super.sendKeyEvent(event);
        }

        @Override public boolean setSelection(int start, int end) {
            return active() && super.setSelection(start, end);
        }

        @Override public void closeConnection() {
            owner.main.removeCallbacks(owner.batchWatchdog);
            owner.batches = 0;
            if (active()) super.closeConnection();
        }
    }

    @android.annotation.SuppressLint("NewApi")
    @android.annotation.TargetApi(33)
    private static final class Api33RemoteInputConnection extends BaseRemoteInputConnection {
        Api33RemoteInputConnection(InputConnection target, RemoteKeyboardInput owner, int revision) {
            super(target, owner, revision);
        }

        @Override public boolean commitText(CharSequence text, int cursor, android.view.inputmethod.TextAttribute attributes) {
            if (!active()) return false;
            if (looksLikePaste(text)) return owner.performPaste(text.toString());
            return owner.afterImeEdit(super.commitText(text, cursor, attributes));
        }

        @Override public boolean setComposingText(CharSequence text, int cursor, android.view.inputmethod.TextAttribute attributes) {
            return active() && owner.afterImeEdit(super.setComposingText(text, cursor, attributes));
        }

        @Override public boolean setComposingRegion(int start, int end, android.view.inputmethod.TextAttribute attributes) {
            return active() && owner.afterImeEdit(super.setComposingRegion(start, end, attributes));
        }

        @Override public boolean replaceText(int start, int end, CharSequence text, int cursor, android.view.inputmethod.TextAttribute attributes) {
            if (!active()) return false;
            if (!owner.composing() && looksLikePaste(text)) return owner.performPaste(text.toString());
            return owner.afterImeEdit(super.replaceText(start, end, text, cursor, attributes));
        }
    }
}

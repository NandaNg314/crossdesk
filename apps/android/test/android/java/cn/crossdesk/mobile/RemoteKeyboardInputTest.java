package cn.crossdesk.mobile;

import android.content.Context;
import android.os.SystemClock;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Regression checks for Chinese punctuation pass-through and IME InputConnection stability. */
@RunWith(AndroidJUnit4.class)
public class RemoteKeyboardInputTest {
    @Test public void extractDirectUnicodeTextCapturesChinesePunctuationVariants() {
        KeyEvent multiple = new KeyEvent(SystemClock.uptimeMillis(), "，", 0, 0);
        assertEquals("，", RemoteKeyboardInput.extractDirectUnicodeText(multiple));

        KeyEvent pair = new KeyEvent(SystemClock.uptimeMillis(), "“”", 0, 0);
        assertEquals("“”", RemoteKeyboardInput.extractDirectUnicodeText(pair));

        KeyEvent unicodeDown = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_UNKNOWN) {
            @Override public int getUnicodeChar() { return '。'; }
        };
        assertEquals("。", RemoteKeyboardInput.extractDirectUnicodeText(unicodeDown));

        KeyEvent deadKeyDown = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_UNKNOWN) {
            @Override public int getUnicodeChar() { return KeyCharacterMap.COMBINING_ACCENT | '`' ; }
        };
        assertNull(RemoteKeyboardInput.extractDirectUnicodeText(deadKeyDown));

        KeyEvent asciiDown = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_COMMA) {
            @Override public int getUnicodeChar() { return ','; }
        };
        assertNull(RemoteKeyboardInput.extractDirectUnicodeText(asciiDown));
    }

    @Test public void sendKeyEventChinesePunctuationPassesThroughAfterCommittedChineseText() {
        List<String> edits = new ArrayList<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            RemoteKeyboardInput input = new RemoteKeyboardInput(context, new RemoteKeyboardInput.Sender() {
                @Override public boolean edit(int deletions, String text) {
                    edits.add(deletions + ":" + text);
                    return true;
                }
                @Override public void key(int code) { }
            });
            input.start();
            InputConnection ic = input.onCreateInputConnection(new EditorInfo());
            assertNotNull(ic);

            assertTrue(ic.commitText("手机控电脑", 1));
            // Trigger direct Unicode punctuation while buffer is still non-empty and before frame flush.
            KeyEvent commaDown = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_UNKNOWN) {
                @Override public int getUnicodeChar() { return '，'; }
            };
            KeyEvent commaUp = new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_UNKNOWN);
            assertTrue(ic.sendKeyEvent(commaDown));
            assertTrue(ic.sendKeyEvent(commaUp));

            // Active InputConnection must still accept subsequent commits after direct punctuation.
            assertTrue(ic.commitText("正常", 1));
            input.flushForDirectSend();
            assertTrue(ic.commitText("。", 1));
            input.flushForDirectSend();
        });

        assertEquals(List.of("0:手机控电脑", "0:，", "0:正常", "0:。"), edits);
    }
}

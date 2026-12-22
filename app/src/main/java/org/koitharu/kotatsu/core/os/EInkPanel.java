package org.koitharu.kotatsu.core.os;

import android.util.Log;
import android.view.View;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** One-shot panel update on the Musnap Aura C. Never change the app's persistent waveform. */
public final class EInkPanel {
	private static final int MODE_FORCE = 34;
	private static final EInkPanel INSTANCE = resolve();

	private final Object receiver;
	private final Method invalidate;
	private boolean failed;

	private EInkPanel(Object receiver, Method invalidate) {
		this.receiver = receiver;
		this.invalidate = invalidate;
	}

	private static EInkPanel resolve() {
		try {
			Class<?> api = Class.forName("android.eink.api.ViewAPI");
			Method method = api.getDeclaredMethod("postInvalidateOnAnimation",
					View.class, int.class, int.class, int.class, int.class, int.class);
			method.setAccessible(true);
			Object receiver = null;
			if (!Modifier.isStatic(method.getModifiers())) {
				var constructor = api.getDeclaredConstructor();
				constructor.setAccessible(true);
				receiver = constructor.newInstance();
			}
			return new EInkPanel(receiver, method);
		} catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
			return null;
		}
	}

	public static boolean isSupported() {
		return INSTANCE != null;
	}

	public static boolean refresh(View root) {
		if (INSTANCE == null || INSTANCE.failed || !root.isAttachedToWindow()
				|| root.getWidth() <= 0 || root.getHeight() <= 0) {
			return false;
		}
		try {
			Object result = INSTANCE.invalidate.invoke(INSTANCE.receiver, root,
					0, 0, root.getWidth(), root.getHeight(), MODE_FORCE);
			return !Boolean.FALSE.equals(result);
		} catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
			INSTANCE.failed = true;
			Log.w("EInkPanel", "Panel refresh unavailable, using flash", error);
			return false;
		}
	}
}

package org.koitharu.kotatsu.reader.ui.pager.webtoon;

import androidx.recyclerview.widget.RecyclerView;

/** Coalesce drags, flings and instant scrolls into a single update after the last movement. */
final class WebtoonRefresh extends RecyclerView.OnScrollListener implements Runnable {
	private static final long IDLE_MS = 150;
	private final RecyclerView list;
	private final Runnable refresh;
	private boolean moved;
	private boolean scaling;

	WebtoonRefresh(RecyclerView list, Runnable refresh) {
		this.list = list;
		this.refresh = refresh;
	}

	@Override
	public void onScrolled(RecyclerView view, int dx, int dy) {
		if (dy != 0) onMovement();
	}

	// Tall panels also scroll internally without moving the RecyclerView.
	void onMovement() {
		if (scaling) return;
		moved = true;
		if (list.getScrollState() == RecyclerView.SCROLL_STATE_IDLE) schedule();
	}

	@Override
	public void onScrollStateChanged(RecyclerView view, int state) {
		if (state == RecyclerView.SCROLL_STATE_IDLE) schedule();
		else list.removeCallbacks(this);
	}

	void setScaling(boolean active) {
		scaling = active;
		if (active) cancel();
	}

	private void schedule() {
		if (!moved) return;
		list.removeCallbacks(this);
		list.postDelayed(this, IDLE_MS);
	}

	void cancel() {
		list.removeCallbacks(this);
		moved = false;
	}

	@Override
	public void run() {
		if (!moved || list.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) return;
		moved = false;
		if (list.isShown() && list.hasWindowFocus()) refresh.run();
	}
}

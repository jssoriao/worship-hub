package dev.jssoriao.worshiphub.kit

/**
 * Every way out of the chart editor (Back, Cancel, a library or church switch, sign-in, a shared file, the player's
 * Chart button) goes through [request]. With nothing unsaved the action goes ahead; with unsaved changes it is kept here
 * while "Save your changes?" shows. The action runs only after the person's choice: Save that worked, or Don't Save.
 * A failed Save and Cancel keep the draft; a failed Save keeps the action too, Cancel drops it.
 */
class EditorExit<A> {
    /** an editor is on screen */
    var open = false
        private set
    /** its text differs from what is stored */
    var dirty = false
        private set
    /** the way out that waits for the answer */
    var pending: A? = null
        private set

    fun opened() {
        open = true
        dirty = false
        pending = null
    }

    fun closed() {
        open = false
        dirty = false
        pending = null
    }

    fun changed(dirty: Boolean) {
        this.dirty = dirty
    }

    /** True when the action can go ahead now; false when it waits for the answer. */
    fun request(action: A): Boolean {
        if (!open || !dirty) return true
        pending = action
        return false
    }

    /** Save worked: the waiting action (once), and nothing is unsaved any more. */
    fun saved(): A? {
        dirty = false
        return pending.also { pending = null }
    }

    /** Don't Save: the waiting action (once); the changes are given up. */
    fun discarded(): A? {
        dirty = false
        return pending.also { pending = null }
    }

    /** Cancel: stay in the editor, nothing is lost. */
    fun cancelled() {
        pending = null
    }
}

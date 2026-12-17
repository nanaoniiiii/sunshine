package com.alkaidlab.sunshine.service

/** Reuse an original buffer queue only while the dispatcher still owns that exact input. */
internal object PhysicalCaptureSurface {
    fun <S : Any> select(original: S?, currentMatching: S?, allocate: () -> S): S =
        if (original != null && original === currentMatching) original else allocate()
}

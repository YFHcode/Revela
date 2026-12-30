package com.revela.core.db

import androidx.room.withTransaction
import com.revela.core.model.Sites

/** Removes websites together with everything Revela concluded from them. */
class SiteEraser(private val db: RevelaDatabase) {

    suspend fun eraseAll() = db.withTransaction {
        db.siteDao().deleteAll()
        for (kind in listOf(Sites.key(""), Sites.PRIVATE_BROWSING)) {
            db.insightDao().deleteNaming(kind)
            db.experimentDao().deleteAbout("$kind%")
        }
    }

    /** From now on this site counts as time in the browser, and so does its past. */
    suspend fun ignore(host: String) = db.withTransaction {
        db.siteDao().ignore(IgnoredSiteEntity(host))
        db.siteDao().forget(host)
        db.insightDao().deleteNaming(host)
        db.experimentDao().deleteAbout(Sites.key(host))
    }
}

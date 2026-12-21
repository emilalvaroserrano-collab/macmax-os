package com.maxos.app.storage

import android.content.Context
import com.maxos.app.skills.ReminderStore
import com.maxos.app.skills.RoutineStore

private fun prefsOf(context: Context) = securePrefs(context.applicationContext, "maxos_skills")

fun routineStore(context: Context) = prefsOf(context).let { p -> RoutineStore({ p.getString(it, null) }, { k, v -> p.edit().putString(k, v).apply() }) }

fun reminderStore(context: Context) = prefsOf(context).let { p -> ReminderStore({ p.getString(it, null) }, { k, v -> p.edit().putString(k, v).apply() }) }

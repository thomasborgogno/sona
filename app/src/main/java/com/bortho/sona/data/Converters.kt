package com.bortho.sona.data

import androidx.room.TypeConverter
import com.bortho.sona.domain.StemLayout
import com.bortho.sona.separation.SeparationEngineType

class Converters {
    @TypeConverter fun guitarMode(v: GuitarMode): String = v.name
    @TypeConverter fun guitarMode(v: String): GuitarMode = GuitarMode.valueOf(v)
    @TypeConverter fun songStatus(v: SongStatus): String = v.name
    @TypeConverter fun songStatus(v: String): SongStatus = SongStatus.valueOf(v)
    @TypeConverter fun role(v: SectionRole): String = v.name
    @TypeConverter fun role(v: String): SectionRole = SectionRole.valueOf(v)
    @TypeConverter fun engine(v: SeparationEngineType): String = v.name
    @TypeConverter fun engine(v: String): SeparationEngineType = SeparationEngineType.valueOf(v)
    @TypeConverter fun layout(v: StemLayout?): String? = v?.name
    @TypeConverter fun layout(v: String?): StemLayout? = v?.let { StemLayout.valueOf(it) }
}

package com.nexo.ai4k.core.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.nexo.ai4k.core.model.CreateStylePreset
import com.nexo.ai4k.core.model.ContentType
import com.nexo.ai4k.core.model.EnhancementLevel
import com.nexo.ai4k.core.model.ExportFormat
import com.nexo.ai4k.core.model.ExportResolution
import com.nexo.ai4k.core.model.MediaType
import com.nexo.ai4k.core.model.PhotoConfig
import com.nexo.ai4k.core.model.Project
import com.nexo.ai4k.core.model.SdAspectRatio
import com.nexo.ai4k.core.model.SdSampler
import com.nexo.ai4k.core.model.Txt2ImgConfig
import com.nexo.ai4k.core.model.VideoConfig
import com.nexo.ai4k.core.model.VideoOutputResolution
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val type: String,
    val createdAt: Long,
    val fileCount: Int,
    val thumbnailUri: String?,
)

@Entity(tableName = "photo_configs")
data class PhotoConfigEntity(
    @PrimaryKey val projectId: String,
    val photoUri: String?,
    val resultUri: String?,
    val contentType: String,
    val level: String,
    val sharpness: Float,
    val denoise: Float,
    val denoisingStrength: Float,
    val codeFormerWeight: Float,
    val preserveLayoutControlNet: Boolean,
    val hdrStrength: Float,
    val clarity: Float,
    val bloom: Float,
    val deband: Float,
    val vibrance: Float,
    val exportResolution: String,
    val exportFormat: String,
    val exportQuality: Int,
    val updatedAt: Long,
)

@Entity(tableName = "video_configs")
data class VideoConfigEntity(
    @PrimaryKey val projectId: String,
    val videoUri: String?,
    val resultUri: String?,
    val sharpenAndDeband: Boolean,
    val hdrBoost: Boolean,
    val interpolate60Fps: Boolean,
    val exportHevc10Bit: Boolean,
    val keepOriginalAudio: Boolean,
    val bitrateMbps: Int,
    val outputResolution: String,
    val updatedAt: Long,
)

@Entity(tableName = "txt2img_configs")
data class Txt2ImgConfigEntity(
    @PrimaryKey val id: String,
    val prompt: String,
    val negativePrompt: String,
    val autoEnhancePrompt: Boolean,
    val stylePreset: String,
    val aspectRatio: String,
    val sampler: String,
    val steps: Int,
    val cfgScale: Float,
    val clipSkip: Int,
    val seed: Long,
    val lastSeedUsed: Long,
    val useLcmLora: Boolean,
    val lcmLoraWeight: Float,
    val useCustomVae: Boolean,
    val enableHiResFix: Boolean,
    val hiResDenoise: Float,
    val enableAutoUpscale4k: Boolean,
    val upscaleResolution: String,
    val enableFaceRestore: Boolean,
    val resultUri: String?,
    val backendUsed: String,
    val updatedAt: Long,
)

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProjectEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ProjectEntity>)

    @Query("UPDATE projects SET name = :newName WHERE id = :id")
    suspend fun rename(id: String, newName: String)

    @Query("UPDATE projects SET thumbnailUri = :thumbnailUri WHERE id = :id")
    suspend fun updateThumbnail(id: String, thumbnailUri: String?)

    @Query("UPDATE projects SET fileCount = fileCount + 1 WHERE id = :id")
    suspend fun incrementFileCount(id: String)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface PhotoConfigDao {
    @Query("SELECT * FROM photo_configs WHERE projectId = :projectId LIMIT 1")
    fun observeById(projectId: String): Flow<PhotoConfigEntity?>

    @Query("SELECT * FROM photo_configs WHERE projectId = :projectId LIMIT 1")
    suspend fun getById(projectId: String): PhotoConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PhotoConfigEntity)

    @Query("DELETE FROM photo_configs WHERE projectId = :projectId")
    suspend fun deleteById(projectId: String)
}

@Dao
interface VideoConfigDao {
    @Query("SELECT * FROM video_configs WHERE projectId = :projectId LIMIT 1")
    fun observeById(projectId: String): Flow<VideoConfigEntity?>

    @Query("SELECT * FROM video_configs WHERE projectId = :projectId LIMIT 1")
    suspend fun getById(projectId: String): VideoConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: VideoConfigEntity)

    @Query("DELETE FROM video_configs WHERE projectId = :projectId")
    suspend fun deleteById(projectId: String)
}

@Dao
interface Txt2ImgConfigDao {
    @Query("SELECT * FROM txt2img_configs WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<Txt2ImgConfigEntity?>

    @Query("SELECT * FROM txt2img_configs ORDER BY updatedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int = 12): Flow<List<Txt2ImgConfigEntity>>

    @Query("SELECT * FROM txt2img_configs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): Txt2ImgConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: Txt2ImgConfigEntity)

    @Query("DELETE FROM txt2img_configs WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Database(
    entities = [
        ProjectEntity::class,
        PhotoConfigEntity::class,
        VideoConfigEntity::class,
        Txt2ImgConfigEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class NexoDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun photoConfigDao(): PhotoConfigDao
    abstract fun videoConfigDao(): VideoConfigDao
    abstract fun txt2ImgConfigDao(): Txt2ImgConfigDao

    companion object {
        @Volatile
        private var INSTANCE: NexoDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `photo_configs` (
                        `projectId` TEXT NOT NULL,
                        `photoUri` TEXT,
                        `resultUri` TEXT,
                        `contentType` TEXT NOT NULL,
                        `level` TEXT NOT NULL,
                        `sharpness` REAL NOT NULL,
                        `denoise` REAL NOT NULL,
                        `denoisingStrength` REAL NOT NULL,
                        `codeFormerWeight` REAL NOT NULL,
                        `preserveLayoutControlNet` INTEGER NOT NULL,
                        `hdrStrength` REAL NOT NULL,
                        `clarity` REAL NOT NULL,
                        `bloom` REAL NOT NULL,
                        `deband` REAL NOT NULL,
                        `vibrance` REAL NOT NULL,
                        `exportResolution` TEXT NOT NULL,
                        `exportFormat` TEXT NOT NULL,
                        `exportQuality` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`projectId`)
                    )
                    """.trimIndent(),
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `video_configs` (
                        `projectId` TEXT NOT NULL,
                        `videoUri` TEXT,
                        `resultUri` TEXT,
                        `sharpenAndDeband` INTEGER NOT NULL,
                        `hdrBoost` INTEGER NOT NULL,
                        `interpolate60Fps` INTEGER NOT NULL,
                        `exportHevc10Bit` INTEGER NOT NULL,
                        `keepOriginalAudio` INTEGER NOT NULL,
                        `bitrateMbps` INTEGER NOT NULL,
                        `outputResolution` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`projectId`)
                    )
                    """.trimIndent(),
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `txt2img_configs` (
                        `id` TEXT NOT NULL,
                        `prompt` TEXT NOT NULL,
                        `negativePrompt` TEXT NOT NULL,
                        `autoEnhancePrompt` INTEGER NOT NULL,
                        `stylePreset` TEXT NOT NULL,
                        `aspectRatio` TEXT NOT NULL,
                        `sampler` TEXT NOT NULL,
                        `steps` INTEGER NOT NULL,
                        `cfgScale` REAL NOT NULL,
                        `clipSkip` INTEGER NOT NULL,
                        `seed` INTEGER NOT NULL,
                        `lastSeedUsed` INTEGER NOT NULL,
                        `useLcmLora` INTEGER NOT NULL,
                        `lcmLoraWeight` REAL NOT NULL,
                        `useCustomVae` INTEGER NOT NULL,
                        `enableHiResFix` INTEGER NOT NULL,
                        `hiResDenoise` REAL NOT NULL,
                        `enableAutoUpscale4k` INTEGER NOT NULL,
                        `upscaleResolution` TEXT NOT NULL,
                        `enableFaceRestore` INTEGER NOT NULL,
                        `resultUri` TEXT,
                        `backendUsed` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
            }
        }

        fun getInstance(context: Context): NexoDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    NexoDatabase::class.java,
                    "nexo4k.db",
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

interface ProjectRepository {
    fun observeProjects(): Flow<List<Project>>
    suspend fun getProject(id: String): Project?
    suspend fun saveProject(project: Project)
    suspend fun renameProject(id: String, newName: String)
    suspend fun updateThumbnail(id: String, thumbnailUri: String?)
    suspend fun incrementFileCount(id: String)
    suspend fun deleteProject(id: String)
    suspend fun seedInitialIfNeeded(isSeededAlready: Boolean, markSeeded: suspend () -> Unit)

    fun observePhotoConfig(projectId: String): Flow<PhotoConfig?>
    suspend fun getPhotoConfig(projectId: String): PhotoConfig?
    suspend fun savePhotoConfig(config: PhotoConfig)

    fun observeVideoConfig(projectId: String): Flow<VideoConfig?>
    suspend fun getVideoConfig(projectId: String): VideoConfig?
    suspend fun saveVideoConfig(config: VideoConfig)

    fun observeTxt2ImgConfig(id: String): Flow<Txt2ImgConfig?>
    fun observeRecentTxt2ImgConfigs(limit: Int = 12): Flow<List<Txt2ImgConfig>>
    suspend fun getTxt2ImgConfig(id: String): Txt2ImgConfig?
    suspend fun saveTxt2ImgConfig(config: Txt2ImgConfig)
    suspend fun deleteTxt2ImgConfig(id: String)
}

class RoomProjectRepository(
    private val dao: ProjectDao,
    private val photoConfigDao: PhotoConfigDao,
    private val videoConfigDao: VideoConfigDao,
    private val txt2ImgConfigDao: Txt2ImgConfigDao,
) : ProjectRepository {

    override fun observeProjects(): Flow<List<Project>> =
        dao.observeAll().map { entities -> entities.map { it.toDomain() } }

    override suspend fun getProject(id: String): Project? =
        dao.getById(id)?.toDomain()

    override suspend fun saveProject(project: Project) {
        dao.upsert(project.toEntity())
    }

    override suspend fun renameProject(id: String, newName: String) {
        dao.rename(id, newName.trim())
    }

    override suspend fun updateThumbnail(id: String, thumbnailUri: String?) {
        dao.updateThumbnail(id, thumbnailUri)
    }

    override suspend fun incrementFileCount(id: String) {
        dao.incrementFileCount(id)
    }

    override suspend fun deleteProject(id: String) {
        dao.deleteById(id)
        photoConfigDao.deleteById(id)
        videoConfigDao.deleteById(id)
    }

    override suspend fun seedInitialIfNeeded(
        isSeededAlready: Boolean,
        markSeeded: suspend () -> Unit,
    ) {
        if (isSeededAlready) return
        markSeeded()
    }

    override fun observePhotoConfig(projectId: String): Flow<PhotoConfig?> =
        photoConfigDao.observeById(projectId).map { it?.toDomain() }

    override suspend fun getPhotoConfig(projectId: String): PhotoConfig? =
        photoConfigDao.getById(projectId)?.toDomain()

    override suspend fun savePhotoConfig(config: PhotoConfig) {
        photoConfigDao.upsert(config.toEntity())
    }

    override fun observeVideoConfig(projectId: String): Flow<VideoConfig?> =
        videoConfigDao.observeById(projectId).map { it?.toDomain() }

    override suspend fun getVideoConfig(projectId: String): VideoConfig? =
        videoConfigDao.getById(projectId)?.toDomain()

    override suspend fun saveVideoConfig(config: VideoConfig) {
        videoConfigDao.upsert(config.toEntity())
    }

    override fun observeTxt2ImgConfig(id: String): Flow<Txt2ImgConfig?> =
        txt2ImgConfigDao.observeById(id).map { it?.toDomain() }

    override fun observeRecentTxt2ImgConfigs(limit: Int): Flow<List<Txt2ImgConfig>> =
        txt2ImgConfigDao.observeRecent(limit).map { list -> list.map { it.toDomain() } }

    override suspend fun getTxt2ImgConfig(id: String): Txt2ImgConfig? =
        txt2ImgConfigDao.getById(id)?.toDomain()

    override suspend fun saveTxt2ImgConfig(config: Txt2ImgConfig) {
        txt2ImgConfigDao.upsert(config.toEntity())
    }

    override suspend fun deleteTxt2ImgConfig(id: String) {
        txt2ImgConfigDao.deleteById(id)
    }

    private fun ProjectEntity.toDomain(): Project = Project(
        id = id,
        name = name,
        type = runCatching { MediaType.valueOf(type) }.getOrDefault(MediaType.PHOTO),
        createdAt = createdAt,
        fileCount = fileCount,
        thumbnailUri = thumbnailUri,
    )

    private fun Project.toEntity(): ProjectEntity = ProjectEntity(
        id = id,
        name = name,
        type = type.name,
        createdAt = createdAt,
        fileCount = fileCount,
        thumbnailUri = thumbnailUri,
    )

    private fun PhotoConfigEntity.toDomain(): PhotoConfig = PhotoConfig(
        projectId = projectId,
        photoUri = photoUri,
        resultUri = resultUri,
        contentType = runCatching { ContentType.valueOf(contentType) }.getOrDefault(ContentType.AUTO),
        level = runCatching { EnhancementLevel.valueOf(level) }.getOrDefault(EnhancementLevel.ENHANCED),
        sharpness = sharpness,
        denoise = denoise,
        denoisingStrength = denoisingStrength,
        codeFormerWeight = codeFormerWeight,
        preserveLayoutControlNet = preserveLayoutControlNet,
        hdrStrength = hdrStrength,
        clarity = clarity,
        bloom = bloom,
        deband = deband,
        vibrance = vibrance,
        exportResolution = runCatching { ExportResolution.valueOf(exportResolution) }.getOrDefault(ExportResolution.QHD_2K),
        exportFormat = runCatching { ExportFormat.valueOf(exportFormat) }.getOrDefault(ExportFormat.PNG),
        exportQuality = exportQuality,
        updatedAt = updatedAt,
    )

    private fun PhotoConfig.toEntity(): PhotoConfigEntity = PhotoConfigEntity(
        projectId = projectId,
        photoUri = photoUri,
        resultUri = resultUri,
        contentType = contentType.name,
        level = level.name,
        sharpness = sharpness,
        denoise = denoise,
        denoisingStrength = denoisingStrength,
        codeFormerWeight = codeFormerWeight,
        preserveLayoutControlNet = preserveLayoutControlNet,
        hdrStrength = hdrStrength,
        clarity = clarity,
        bloom = bloom,
        deband = deband,
        vibrance = vibrance,
        exportResolution = exportResolution.name,
        exportFormat = exportFormat.name,
        exportQuality = exportQuality,
        updatedAt = if (updatedAt > 0L) updatedAt else System.currentTimeMillis(),
    )

    private fun VideoConfigEntity.toDomain(): VideoConfig = VideoConfig(
        projectId = projectId,
        videoUri = videoUri,
        resultUri = resultUri,
        sharpenAndDeband = sharpenAndDeband,
        hdrBoost = hdrBoost,
        interpolate60Fps = interpolate60Fps,
        exportHevc10Bit = exportHevc10Bit,
        keepOriginalAudio = keepOriginalAudio,
        bitrateMbps = bitrateMbps,
        outputResolution = runCatching { VideoOutputResolution.valueOf(outputResolution) }
            .getOrDefault(VideoOutputResolution.P1080),
        updatedAt = updatedAt,
    )

    private fun VideoConfig.toEntity(): VideoConfigEntity = VideoConfigEntity(
        projectId = projectId,
        videoUri = videoUri,
        resultUri = resultUri,
        sharpenAndDeband = sharpenAndDeband,
        hdrBoost = hdrBoost,
        interpolate60Fps = interpolate60Fps,
        exportHevc10Bit = exportHevc10Bit,
        keepOriginalAudio = keepOriginalAudio,
        bitrateMbps = bitrateMbps,
        outputResolution = outputResolution.name,
        updatedAt = if (updatedAt > 0L) updatedAt else System.currentTimeMillis(),
    )

    private fun Txt2ImgConfigEntity.toDomain(): Txt2ImgConfig = Txt2ImgConfig(
        id = id,
        prompt = prompt,
        negativePrompt = negativePrompt,
        autoEnhancePrompt = autoEnhancePrompt,
        stylePreset = runCatching { CreateStylePreset.valueOf(stylePreset) }.getOrDefault(CreateStylePreset.PHOTOREALISTIC),
        aspectRatio = runCatching { SdAspectRatio.valueOf(aspectRatio) }.getOrDefault(SdAspectRatio.SQUARE_1_1),
        sampler = runCatching { SdSampler.valueOf(sampler) }.getOrDefault(SdSampler.DPM_PP_2M),
        steps = steps,
        cfgScale = cfgScale,
        clipSkip = clipSkip,
        seed = seed,
        lastSeedUsed = lastSeedUsed,
        useLcmLora = useLcmLora,
        lcmLoraWeight = lcmLoraWeight,
        useCustomVae = useCustomVae,
        enableHiResFix = enableHiResFix,
        hiResDenoise = hiResDenoise,
        enableAutoUpscale4k = enableAutoUpscale4k,
        upscaleResolution = runCatching { ExportResolution.valueOf(upscaleResolution) }.getOrDefault(ExportResolution.QHD_2K),
        enableFaceRestore = enableFaceRestore,
        resultUri = resultUri,
        backendUsed = backendUsed,
        updatedAt = updatedAt,
    )

    private fun Txt2ImgConfig.toEntity(): Txt2ImgConfigEntity = Txt2ImgConfigEntity(
        id = id,
        prompt = prompt,
        negativePrompt = negativePrompt,
        autoEnhancePrompt = autoEnhancePrompt,
        stylePreset = stylePreset.name,
        aspectRatio = aspectRatio.name,
        sampler = sampler.name,
        steps = steps,
        cfgScale = cfgScale,
        clipSkip = clipSkip,
        seed = seed,
        lastSeedUsed = lastSeedUsed,
        useLcmLora = useLcmLora,
        lcmLoraWeight = lcmLoraWeight,
        useCustomVae = useCustomVae,
        enableHiResFix = enableHiResFix,
        hiResDenoise = hiResDenoise,
        enableAutoUpscale4k = enableAutoUpscale4k,
        upscaleResolution = upscaleResolution.name,
        enableFaceRestore = enableFaceRestore,
        resultUri = resultUri,
        backendUsed = backendUsed,
        updatedAt = if (updatedAt > 0L) updatedAt else System.currentTimeMillis(),
    )
}

---
name: room-database-integration
description: Step-by-step workflow for implementing local SQLite persistence with Room, KSP, schema migrations, reactive Flow queries, and Robolectric database tests.
---

# Room Database Integration Workflow

## When to Use
- Persisting structured device-local records (configs, cached metadata, local history, drafts) using Room + KSP.
- Adding or modifying Room `@Entity` tables and writing safe schema `Migration`s.

## Step-by-Step Workflow
1. **Configure Gradle & KSP**
   - Use Kotlin Symbol Processing (`ksp`) instead of `kapt` for `androidx.room:room-compiler`.
   - Enable schema export (`ksp { arg("room.schemaLocation", "$projectDir/schemas") }`) so every schema version is tracked for migration testing.
2. **Model Entities & TypeConverters**
   - Keep pure domain models (`core/model/`) free of `android.*` and Room annotations.
   - Define Room `@Entity` tables and `@TypeConverter`s inside the data module (`core/data/`), using explicit `@PrimaryKey`, indexed foreign keys (`@ForeignKey(..., onDelete = ForeignKey.CASCADE)`), and non-null defaults.
3. **Design Reactive DAOs**
   - Return `Flow<List<Entity>>` / `Flow<Entity?>` for reactive UI observation.
   - Use `suspend` functions for one-shot reads/writes (`@Upsert`, `@Insert(onConflict = OnConflictStrategy.REPLACE)`, `@Query`, `@Transaction`).
4. **Configure Database & Explicit Migrations**
   - Never use `fallbackToDestructiveMigration()` in production when user records must survive app updates.
   - Increment `@Database(version = N)` on every schema change and add an explicit `Migration(N - 1, N)` executing exact `ALTER TABLE` / `CREATE TABLE` SQL.
5. **Wrap in Repository & Verify**
   - Expose a clean repository interface (`ProjectRepository`) returning domain models and `Flow`s, running blocking file/DB work on `Dispatchers.IO`.
   - Write unit/Robolectric tests covering CRUD, foreign-key cascade deletes, and `MigrationTestHelper` / in-memory DB assertions.

## Guardrails
- Never access Room DAOs on `Dispatchers.Main` (`allowMainThreadQueries()` is forbidden).
- Never store large binary blobs (images, videos, ML weights) inside SQLite rows—store file paths/URIs in Room and keep heavy files in `context.filesDir`.
- If data requires cross-device cloud sync or multi-user sharing, choose a cloud backend instead of Room.

## Verification Checklist
- [ ] `room-compiler` runs via KSP with schema JSON exported.
- [ ] Every schema bump includes a tested `Migration`.
- [ ] Heavy blobs stay on filesystem, not in SQLite columns.
- [ ] Repository tests pass on JVM/Robolectric.

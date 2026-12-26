//! Cross-platform SQLite persistence layer for Sip (desktop-compatible schema + FTS5 + FSRS +
//! books + highlights + learning analytics + WebDAV sync tombstones + settings).
use crate::feed_parser::sha256_short;
use crate::fsrs::{create_empty_card, schedule_next, SavedCard};
use crate::model::{
    clean_highlight_color_and_note, BookBookmark, BookItem, HighlightItem, PersonalFeed, RssArticle,
};
use anyhow::{anyhow, Result};
use chrono::{Local, NaiveDate, TimeZone, Timelike};
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashSet};
use std::path::Path;

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VocabCardRow {
    pub word: String,
    pub context: String,
    pub meaning: String,
    #[serde(default)]
    pub ipa: String,
    #[serde(default)]
    pub tag: String,
    pub created_at: i64,
    pub card: SavedCard,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StudyDayStat {
    pub day: String,
    pub total_seconds: f64,
    pub article_seconds: f64,
    pub book_seconds: f64,
    pub media_seconds: f64,
    pub vocab_seconds: f64,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StatsOverview {
    pub range: String,
    pub total_seconds: f64,
    pub article_seconds: f64,
    pub book_seconds: f64,
    pub media_seconds: f64,
    pub vocab_seconds: f64,
    pub current_streak_days: i64,
    pub best_streak_days: i64,
    pub active_days_count: usize,
    pub articles_read_count: i64,
    pub bookmarks_count: i64,
    pub books_total_count: i64,
    pub books_finished_count: i64,
    pub highlights_count: i64,
    pub vocab_total_count: i64,
    pub vocab_due_count: i64,
    pub vocab_mastered_count: i64,
    pub daily: Vec<StudyDayStat>,
}

pub struct SipStore {
    conn: Connection,
}

impl SipStore {
    pub fn open(path: &Path) -> Result<Self> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let conn = Connection::open(path)?;
        Self::from_connection(conn)
    }

    pub fn open_in_memory() -> Result<Self> {
        let conn = Connection::open_in_memory()?;
        Self::from_connection(conn)
    }

    fn from_connection(conn: Connection) -> Result<Self> {
        conn.busy_timeout(std::time::Duration::from_secs(5))?;
        let _ = conn.pragma_update(None, "journal_mode", "WAL");
        let _ = conn.pragma_update(None, "synchronous", "NORMAL");

        conn.execute_batch(
            "
            CREATE TABLE IF NOT EXISTS personal_feeds (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                url TEXT NOT NULL UNIQUE,
                group_name TEXT NOT NULL DEFAULT '',
                site_url TEXT,
                updated_at INTEGER NOT NULL DEFAULT 0,
                last_error TEXT,
                feed_kind TEXT NOT NULL DEFAULT 'rss',
                platform TEXT NOT NULL DEFAULT '',
                handle TEXT NOT NULL DEFAULT '',
                avatar_url TEXT,
                created_at INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS articles (
                id TEXT PRIMARY KEY,
                source_id TEXT NOT NULL,
                source_name TEXT NOT NULL,
                origin TEXT NOT NULL,
                title TEXT NOT NULL,
                title_zh TEXT,
                summary TEXT NOT NULL DEFAULT '',
                link TEXT NOT NULL,
                image TEXT,
                audio_url TEXT,
                video_url TEXT,
                published TEXT,
                published_ts INTEGER NOT NULL DEFAULT 0,
                content_html TEXT,
                fetched_at INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS read_state (
                article_id TEXT PRIMARY KEY,
                read_at INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS bookmarks (
                article_id TEXT PRIMARY KEY,
                bookmarked_at INTEGER NOT NULL,
                note TEXT
            );
            CREATE TABLE IF NOT EXISTS vocabulary_cards (
                word TEXT PRIMARY KEY,
                context TEXT NOT NULL DEFAULT '',
                meaning TEXT NOT NULL DEFAULT '',
                ipa TEXT NOT NULL DEFAULT '',
                tag TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                due_at INTEGER NOT NULL,
                card_json TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS books (
                id TEXT PRIMARY KEY,
                file_path TEXT NOT NULL,
                file_name TEXT NOT NULL,
                format TEXT NOT NULL,
                file_size INTEGER NOT NULL DEFAULT 0,
                file_hash TEXT NOT NULL DEFAULT '',
                title TEXT NOT NULL,
                author TEXT NOT NULL DEFAULT '',
                language TEXT NOT NULL DEFAULT '',
                cover_path TEXT,
                status TEXT NOT NULL DEFAULT 'unread',
                progress_fraction REAL NOT NULL DEFAULT 0.0,
                last_cfi TEXT NOT NULL DEFAULT '',
                last_page INTEGER NOT NULL DEFAULT 1,
                total_pages INTEGER NOT NULL DEFAULT 0,
                current_chapter TEXT NOT NULL DEFAULT '',
                reading_seconds INTEGER NOT NULL DEFAULT 0,
                is_starter INTEGER NOT NULL DEFAULT 0,
                starter_id TEXT,
                linked_only INTEGER NOT NULL DEFAULT 0,
                source_tag TEXT NOT NULL DEFAULT 'local',
                added_at INTEGER NOT NULL DEFAULT 0,
                last_read_at INTEGER NOT NULL DEFAULT 0,
                description TEXT NOT NULL DEFAULT '',
                tags TEXT NOT NULL DEFAULT '',
                publisher TEXT NOT NULL DEFAULT '',
                isbn TEXT NOT NULL DEFAULT '',
                rating REAL NOT NULL DEFAULT 0.0,
                audio_path TEXT NOT NULL DEFAULT '',
                sync_status TEXT NOT NULL DEFAULT '',
                remote_path TEXT NOT NULL DEFAULT '',
                meta_updated_at INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS book_bookmarks (
                id TEXT PRIMARY KEY,
                book_id TEXT NOT NULL,
                label TEXT NOT NULL,
                cfi TEXT NOT NULL DEFAULT '',
                page INTEGER NOT NULL DEFAULT 1,
                fraction REAL NOT NULL DEFAULT 0.0,
                chapter TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS highlights (
                id TEXT PRIMARY KEY,
                source_kind TEXT NOT NULL,
                source_id TEXT NOT NULL DEFAULT '',
                source_title TEXT NOT NULL DEFAULT '',
                source_author TEXT NOT NULL DEFAULT '',
                source_url TEXT NOT NULL DEFAULT '',
                quote_orig TEXT NOT NULL DEFAULT '',
                quote_zh TEXT NOT NULL DEFAULT '',
                note TEXT NOT NULL DEFAULT '',
                time_label TEXT NOT NULL DEFAULT '',
                timestamp_sec REAL,
                created_at INTEGER NOT NULL,
                color TEXT NOT NULL DEFAULT 'amber',
                tags_json TEXT NOT NULL DEFAULT '[]',
                anchor_json TEXT NOT NULL DEFAULT '{}',
                position_order REAL NOT NULL DEFAULT 0.0,
                external_id TEXT NOT NULL DEFAULT ''
            );
            CREATE TABLE IF NOT EXISTS study_pulse (
                day TEXT NOT NULL,
                hour INTEGER NOT NULL,
                modality TEXT NOT NULL,
                item_id TEXT NOT NULL,
                source_id TEXT NOT NULL DEFAULT '',
                source_title TEXT NOT NULL DEFAULT '',
                item_title TEXT NOT NULL DEFAULT '',
                seconds REAL NOT NULL DEFAULT 0.0,
                foreign_flag INTEGER NOT NULL DEFAULT 0,
                translated_flag INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (day, hour, modality, item_id)
            );
            CREATE TABLE IF NOT EXISTS kv_settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS sync_tombstones (
                entity_kind TEXT NOT NULL,
                entity_key TEXT NOT NULL,
                deleted_at INTEGER NOT NULL,
                PRIMARY KEY (entity_kind, entity_key)
            );
            CREATE INDEX IF NOT EXISTS idx_articles_ts ON articles(published_ts DESC, fetched_at DESC);
            CREATE INDEX IF NOT EXISTS idx_articles_source ON articles(source_id, published_ts DESC);
            CREATE INDEX IF NOT EXISTS idx_vocab_due ON vocabulary_cards(due_at ASC, created_at DESC);
            CREATE INDEX IF NOT EXISTS idx_books_last_read ON books(last_read_at DESC, added_at DESC);
            CREATE INDEX IF NOT EXISTS idx_book_bookmarks_book ON book_bookmarks(book_id, created_at DESC);
            CREATE INDEX IF NOT EXISTS idx_highlights_created ON highlights(created_at DESC);
            CREATE INDEX IF NOT EXISTS idx_study_pulse_day ON study_pulse(day ASC);
            ",
        )?;

        let store = Self { conn };
        store.ensure_column_migrations();
        store.ensure_fts5()?;
        Ok(store)
    }

    fn ensure_column_migrations(&self) {
        let migrations = [
            "ALTER TABLE bookmarks ADD COLUMN note TEXT",
            "ALTER TABLE vocabulary_cards ADD COLUMN ipa TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE vocabulary_cards ADD COLUMN tag TEXT NOT NULL DEFAULT ''",
        ];
        for sql in migrations {
            let _ = self.conn.execute(sql, []);
        }
    }

    fn ensure_fts5(&self) -> Result<()> {
        self.conn.execute_batch(
            "
            CREATE VIRTUAL TABLE IF NOT EXISTS articles_fts USING fts5(
                article_id UNINDEXED,
                title,
                title_zh,
                summary,
                source_name,
                tokenize='trigram'
            );
            CREATE TRIGGER IF NOT EXISTS trg_articles_fts_ai AFTER INSERT ON articles BEGIN
                DELETE FROM articles_fts WHERE article_id = NEW.id;
                INSERT INTO articles_fts(article_id, title, title_zh, summary, source_name)
                VALUES (NEW.id, NEW.title, COALESCE(NEW.title_zh,''), NEW.summary, NEW.source_name);
            END;
            CREATE TRIGGER IF NOT EXISTS trg_articles_fts_au AFTER UPDATE ON articles BEGIN
                DELETE FROM articles_fts WHERE article_id = OLD.id;
                INSERT INTO articles_fts(article_id, title, title_zh, summary, source_name)
                VALUES (NEW.id, NEW.title, COALESCE(NEW.title_zh,''), NEW.summary, NEW.source_name);
            END;
            CREATE TRIGGER IF NOT EXISTS trg_articles_fts_ad AFTER DELETE ON articles BEGIN
                DELETE FROM articles_fts WHERE article_id = OLD.id;
            END;
            ",
        )?;
        Ok(())
    }

    // ── KV Settings & Sync Tombstones ────────────────────────────────────────

    pub fn get_kv(&self, key: &str) -> Result<Option<String>> {
        self.conn
            .query_row(
                "SELECT value FROM kv_settings WHERE key = ?1",
                params![key],
                |r| r.get(0),
            )
            .optional()
            .map_err(Into::into)
    }

    pub fn set_kv(&self, key: &str, value: &str) -> Result<()> {
        self.conn.execute(
            "INSERT INTO kv_settings(key, value) VALUES (?1, ?2)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![key, value],
        )?;
        Ok(())
    }

    pub fn get_portable_settings_map(&self) -> Result<BTreeMap<String, serde_json::Value>> {
        let raw = self.get_kv("portable_settings")?.unwrap_or_default();
        Ok(serde_json::from_str(&raw).unwrap_or_default())
    }

    pub fn save_portable_settings_map(
        &self,
        values: &BTreeMap<String, serde_json::Value>,
        updated_at: i64,
    ) -> Result<()> {
        self.set_kv("portable_settings", &serde_json::to_string(values)?)?;
        self.set_kv("sip_settings_updated_at", &updated_at.to_string())?;
        Ok(())
    }

    pub fn record_tombstone(&self, kind: &str, key: &str, deleted_at: i64) -> Result<()> {
        if key.trim().is_empty() {
            return Ok(());
        }
        self.conn.execute(
            "INSERT INTO sync_tombstones(entity_kind, entity_key, deleted_at)
             VALUES (?1, ?2, ?3)
             ON CONFLICT(entity_kind, entity_key) DO UPDATE SET
               deleted_at = MAX(sync_tombstones.deleted_at, excluded.deleted_at)",
            params![kind, key.trim(), deleted_at],
        )?;
        Ok(())
    }

    pub fn clear_tombstone(&self, kind: &str, key: &str) -> Result<()> {
        self.conn.execute(
            "DELETE FROM sync_tombstones WHERE entity_kind = ?1 AND entity_key = ?2",
            params![kind, key.trim()],
        )?;
        Ok(())
    }

    pub fn list_tombstones(&self, kind: &str) -> Result<Vec<(String, i64)>> {
        let mut stmt = self.conn.prepare(
            "SELECT entity_key, deleted_at FROM sync_tombstones WHERE entity_kind = ?1",
        )?;
        let rows = stmt.query_map(params![kind], |r| Ok((r.get(0)?, r.get(1)?)))?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    // ── Feeds & Articles ─────────────────────────────────────────────────────

    pub fn upsert_feed(&self, feed: &PersonalFeed) -> Result<()> {
        let _ = self.clear_tombstone("feed", &feed.id);
        let _ = self.clear_tombstone("feed_url", &feed.url.trim().to_ascii_lowercase());
        self.conn.execute(
            "INSERT INTO personal_feeds(id, title, url, group_name, site_url, updated_at, last_error, feed_kind, platform, handle, avatar_url, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)
             ON CONFLICT(url) DO UPDATE SET
               title = excluded.title,
               group_name = CASE WHEN excluded.group_name != '' THEN excluded.group_name ELSE personal_feeds.group_name END,
               site_url = COALESCE(excluded.site_url, personal_feeds.site_url),
               updated_at = MAX(personal_feeds.updated_at, excluded.updated_at),
               last_error = excluded.last_error",
            params![
                feed.id,
                feed.title,
                feed.url,
                feed.group_name,
                feed.site_url,
                feed.updated_at,
                feed.last_error,
                feed.feed_kind,
                feed.platform,
                feed.handle,
                feed.avatar_url,
                feed.created_at
            ],
        )?;
        Ok(())
    }

    pub fn list_feeds(&self) -> Result<Vec<PersonalFeed>> {
        let mut stmt = self.conn.prepare(
            "SELECT f.id, f.title, f.url, f.group_name, f.site_url, f.updated_at, f.last_error,
                    f.feed_kind, f.platform, f.handle, f.avatar_url, f.created_at,
                    (SELECT COUNT(*) FROM articles a WHERE a.source_id = f.id) AS article_count,
                    (SELECT COUNT(*) FROM articles a LEFT JOIN read_state r ON r.article_id = a.id
                     WHERE a.source_id = f.id AND r.article_id IS NULL) AS unread_count,
                    COALESCE((SELECT MAX(a.published_ts) FROM articles a WHERE a.source_id = f.id), 0) AS latest_ts
             FROM personal_feeds f
             ORDER BY f.group_name ASC, f.title ASC",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(PersonalFeed {
                id: row.get(0)?,
                title: row.get(1)?,
                url: row.get(2)?,
                group_name: row.get(3)?,
                site_url: row.get(4)?,
                updated_at: row.get(5)?,
                last_error: row.get(6)?,
                feed_kind: row.get(7)?,
                platform: row.get(8)?,
                handle: row.get(9)?,
                avatar_url: row.get(10)?,
                created_at: row.get(11)?,
                article_count: row.get(12)?,
                unread_count: row.get(13)?,
                latest_published_ts: row.get(14)?,
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn remove_feed(&self, feed_id: &str) -> Result<()> {
        let now_ms = chrono::Utc::now().timestamp_millis();
        self.remove_feed_with_tombstone(feed_id, now_ms)
    }

    pub fn remove_feed_with_tombstone(&self, feed_id: &str, deleted_at: i64) -> Result<()> {
        let url: Option<String> = self
            .conn
            .query_row(
                "SELECT url FROM personal_feeds WHERE id = ?1",
                params![feed_id],
                |r| r.get(0),
            )
            .optional()?;
        self.conn
            .execute("DELETE FROM personal_feeds WHERE id = ?1", params![feed_id])?;
        self.record_tombstone("feed", feed_id, deleted_at)?;
        if let Some(u) = url {
            self.record_tombstone("feed_url", &u.trim().to_ascii_lowercase(), deleted_at)?;
        }
        Ok(())
    }

    pub fn upsert_articles(&mut self, articles: &[RssArticle], fetched_at: i64) -> Result<usize> {
        let tx = self.conn.transaction()?;
        let mut added = 0usize;
        for a in articles {
            let changed = tx.execute(
                "INSERT INTO articles(id, source_id, source_name, origin, title, title_zh, summary, link, image, audio_url, video_url, published, published_ts, content_html, fetched_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15)
                 ON CONFLICT(id) DO UPDATE SET
                   title = excluded.title,
                   summary = CASE WHEN excluded.summary != '' THEN excluded.summary ELSE articles.summary END,
                   content_html = COALESCE(excluded.content_html, articles.content_html),
                   image = COALESCE(excluded.image, articles.image),
                   audio_url = COALESCE(excluded.audio_url, articles.audio_url),
                   published_ts = CASE WHEN excluded.published_ts > 0 THEN excluded.published_ts ELSE articles.published_ts END",
                params![
                    a.id,
                    a.source_id,
                    a.source_name,
                    a.origin,
                    a.title,
                    a.title_zh,
                    a.summary,
                    a.link,
                    a.image,
                    a.audio_url,
                    a.video_url,
                    a.published,
                    a.published_ts,
                    a.content_html,
                    fetched_at
                ],
            )?;
            added += changed;
        }
        tx.commit()?;
        Ok(added)
    }

    fn map_article(row: &rusqlite::Row<'_>) -> rusqlite::Result<RssArticle> {
        Ok(RssArticle {
            id: row.get(0)?,
            source_id: row.get(1)?,
            source_name: row.get(2)?,
            origin: row.get(3)?,
            title: row.get(4)?,
            title_zh: row.get(5)?,
            summary: row.get(6)?,
            link: row.get(7)?,
            image: row.get(8)?,
            audio_url: row.get(9)?,
            video_url: row.get(10)?,
            published: row.get(11)?,
            published_ts: row.get(12)?,
            content_html: row.get(13)?,
            is_read: row.get::<_, i64>(14)? != 0,
            is_bookmarked: row.get::<_, i64>(15)? != 0,
            highlight_count: row.get::<_, i64>(16).unwrap_or(0),
            ..Default::default()
        })
    }

    pub fn list_articles(
        &self,
        source_id: Option<&str>,
        bookmarked_only: bool,
        limit: usize,
    ) -> Result<Vec<RssArticle>> {
        let mut sql = String::from(
            "SELECT a.id, a.source_id, a.source_name, a.origin, a.title, a.title_zh, a.summary,
                    a.link, a.image, a.audio_url, a.video_url, a.published, a.published_ts, a.content_html,
                    CASE WHEN r.article_id IS NOT NULL THEN 1 ELSE 0 END AS is_read,
                    CASE WHEN b.article_id IS NOT NULL THEN 1 ELSE 0 END AS is_bookmarked,
                    (SELECT COUNT(*) FROM highlights h WHERE h.source_id = a.id) AS hl_count
             FROM articles a
             LEFT JOIN read_state r ON r.article_id = a.id
             LEFT JOIN bookmarks b ON b.article_id = a.id
             WHERE 1=1",
        );
        if source_id.is_some() {
            sql.push_str(" AND a.source_id = ?1");
        }
        if bookmarked_only {
            sql.push_str(" AND b.article_id IS NOT NULL");
        }
        sql.push_str(" ORDER BY a.published_ts DESC, a.fetched_at DESC LIMIT ?");
        let lim = limit as i64;
        let mut stmt = self.conn.prepare(&sql)?;
        let rows = if let Some(sid) = source_id {
            stmt.query_map(params![sid, lim], Self::map_article)?
        } else {
            stmt.query_map(params![lim], Self::map_article)?
        };
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn search_articles(&self, query: &str, limit: usize) -> Result<Vec<RssArticle>> {
        let trimmed = query.trim();
        if trimmed.is_empty() {
            return Ok(Vec::new());
        }
        let lim = limit as i64;
        let char_count = trimmed.chars().count();
        let like_pattern = format!(
            "%{}%",
            trimmed
                .replace('\\', "\\\\")
                .replace('%', "\\%")
                .replace('_', "\\_")
        );

        let sql = if char_count >= 3 && !trimmed.contains('"') {
            "SELECT a.id, a.source_id, a.source_name, a.origin, a.title, a.title_zh, a.summary,
                    a.link, a.image, a.audio_url, a.video_url, a.published, a.published_ts, a.content_html,
                    CASE WHEN r.article_id IS NOT NULL THEN 1 ELSE 0 END AS is_read,
                    CASE WHEN b.article_id IS NOT NULL THEN 1 ELSE 0 END AS is_bookmarked,
                    (SELECT COUNT(*) FROM highlights h WHERE h.source_id = a.id) AS hl_count
             FROM articles a
             LEFT JOIN read_state r ON r.article_id = a.id
             LEFT JOIN bookmarks b ON b.article_id = a.id
             WHERE a.id IN (SELECT article_id FROM articles_fts WHERE articles_fts MATCH ?1)
                OR a.content_html LIKE ?2 ESCAPE '\\'
             ORDER BY a.published_ts DESC, a.fetched_at DESC
             LIMIT ?3"
        } else {
            "SELECT a.id, a.source_id, a.source_name, a.origin, a.title, a.title_zh, a.summary,
                    a.link, a.image, a.audio_url, a.video_url, a.published, a.published_ts, a.content_html,
                    CASE WHEN r.article_id IS NOT NULL THEN 1 ELSE 0 END AS is_read,
                    CASE WHEN b.article_id IS NOT NULL THEN 1 ELSE 0 END AS is_bookmarked,
                    (SELECT COUNT(*) FROM highlights h WHERE h.source_id = a.id) AS hl_count
             FROM articles a
             LEFT JOIN read_state r ON r.article_id = a.id
             LEFT JOIN bookmarks b ON b.article_id = a.id
             WHERE a.title LIKE ?2 ESCAPE '\\'
                OR COALESCE(a.title_zh,'') LIKE ?2 ESCAPE '\\'
                OR a.summary LIKE ?2 ESCAPE '\\'
                OR COALESCE(a.content_html,'') LIKE ?2 ESCAPE '\\'
             ORDER BY a.published_ts DESC, a.fetched_at DESC
             LIMIT ?3"
        };

        let mut stmt = self.conn.prepare(sql)?;
        let rows = if char_count >= 3 && !trimmed.contains('"') {
            let fts_q = format!("\"{}\"", trimmed.replace('"', ""));
            stmt.query_map(params![fts_q, like_pattern, lim], Self::map_article)?
        } else {
            stmt.query_map(params![like_pattern, lim], Self::map_article)?
        };
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn mark_read(&self, article_id: &str, read_at: i64) -> Result<()> {
        self.conn.execute(
            "INSERT INTO read_state(article_id, read_at) VALUES (?1, ?2)
             ON CONFLICT(article_id) DO UPDATE SET read_at = MAX(read_state.read_at, excluded.read_at)",
            params![article_id, read_at],
        )?;
        Ok(())
    }

    pub fn list_read_state_recent(&self, min_ts: i64, limit: usize) -> Result<Vec<(String, i64)>> {
        let mut stmt = self.conn.prepare(
            "SELECT article_id, read_at FROM read_state WHERE read_at >= ?1 ORDER BY read_at DESC LIMIT ?2",
        )?;
        let rows = stmt.query_map(params![min_ts, limit as i64], |r| Ok((r.get(0)?, r.get(1)?)))?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn set_bookmark(&self, article_id: &str, bookmarked: bool, now_ms: i64) -> Result<()> {
        self.set_bookmark_with_note(article_id, bookmarked, None, now_ms)
    }

    pub fn set_bookmark_with_note(
        &self,
        article_id: &str,
        bookmarked: bool,
        note: Option<&str>,
        now_ms: i64,
    ) -> Result<()> {
        if bookmarked {
            let _ = self.clear_tombstone("bookmark", article_id);
            self.conn.execute(
                "INSERT INTO bookmarks(article_id, bookmarked_at, note) VALUES (?1, ?2, ?3)
                 ON CONFLICT(article_id) DO UPDATE SET
                   bookmarked_at = excluded.bookmarked_at,
                   note = COALESCE(excluded.note, bookmarks.note)",
                params![article_id, now_ms, note],
            )?;
        } else {
            self.conn.execute(
                "DELETE FROM bookmarks WHERE article_id = ?1",
                params![article_id],
            )?;
            self.record_tombstone("bookmark", article_id, now_ms)?;
        }
        Ok(())
    }

    pub fn list_bookmarks_raw(&self) -> Result<Vec<(String, i64, Option<String>)>> {
        let mut stmt = self
            .conn
            .prepare("SELECT article_id, bookmarked_at, note FROM bookmarks")?;
        let rows = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    // ── Books & Bookmarks ────────────────────────────────────────────────────

    pub fn upsert_book(&self, book: &BookItem) -> Result<()> {
        self.conn.execute(
            "INSERT INTO books (
                id, file_path, file_name, format, file_size, file_hash,
                title, author, language, cover_path, status,
                progress_fraction, last_cfi, last_page, total_pages, current_chapter,
                reading_seconds, is_starter, starter_id, linked_only, source_tag,
                added_at, last_read_at,
                description, tags, publisher, isbn, rating, audio_path,
                sync_status, remote_path, meta_updated_at
            ) VALUES (
                ?1, ?2, ?3, ?4, ?5, ?6,
                ?7, ?8, ?9, ?10, ?11,
                ?12, ?13, ?14, ?15, ?16,
                ?17, ?18, ?19, ?20, ?21,
                ?22, ?23,
                ?24, ?25, ?26, ?27, ?28, ?29,
                ?30, ?31, ?32
            ) ON CONFLICT(id) DO UPDATE SET
                file_path = CASE WHEN excluded.file_path != '' THEN excluded.file_path ELSE books.file_path END,
                title = excluded.title,
                author = CASE WHEN excluded.author != '' THEN excluded.author ELSE books.author END,
                language = CASE WHEN excluded.language != '' THEN excluded.language ELSE books.language END,
                cover_path = COALESCE(excluded.cover_path, books.cover_path),
                status = excluded.status,
                progress_fraction = MAX(books.progress_fraction, excluded.progress_fraction),
                last_page = CASE WHEN excluded.last_page > 0 THEN excluded.last_page ELSE books.last_page END,
                total_pages = MAX(books.total_pages, excluded.total_pages),
                current_chapter = CASE WHEN excluded.current_chapter != '' THEN excluded.current_chapter ELSE books.current_chapter END,
                reading_seconds = MAX(books.reading_seconds, excluded.reading_seconds),
                last_read_at = MAX(books.last_read_at, excluded.last_read_at),
                meta_updated_at = MAX(books.meta_updated_at, excluded.meta_updated_at)",
            params![
                book.id,
                book.file_path,
                book.file_name,
                book.format,
                book.file_size,
                book.file_hash,
                book.title,
                book.author,
                book.language,
                book.cover_path,
                if book.status.is_empty() { "unread" } else { &book.status },
                book.progress_fraction,
                book.last_cfi,
                book.last_page,
                book.total_pages,
                book.current_chapter,
                book.reading_seconds,
                if book.is_starter { 1 } else { 0 },
                book.starter_id,
                if book.linked_only { 1 } else { 0 },
                if book.source_tag.is_empty() { "local" } else { &book.source_tag },
                book.added_at,
                book.last_read_at,
                book.description,
                book.tags,
                book.publisher,
                book.isbn,
                book.rating,
                book.audio_path,
                book.sync_status,
                book.remote_path,
                book.meta_updated_at,
            ],
        )?;
        Ok(())
    }

    pub fn update_book_progress(
        &self,
        book_id: &str,
        cfi: &str,
        fraction: f64,
        page: i64,
        total_pages: i64,
        chapter: &str,
        add_seconds: i64,
        now_ms: i64,
    ) -> Result<()> {
        let clamped_frac = fraction.clamp(0.0, 1.0);
        let status = if clamped_frac >= 0.98 {
            "finished"
        } else if clamped_frac > 0.0 || page > 1 || add_seconds > 0 {
            "reading"
        } else {
            "unread"
        };
        self.conn.execute(
            "UPDATE books SET
                last_cfi = CASE WHEN ?2 != '' THEN ?2 ELSE last_cfi END,
                progress_fraction = ?3,
                last_page = ?4,
                total_pages = CASE WHEN ?5 > 0 THEN ?5 ELSE total_pages END,
                current_chapter = CASE WHEN ?6 != '' THEN ?6 ELSE current_chapter END,
                reading_seconds = reading_seconds + ?7,
                status = ?8,
                last_read_at = ?9
             WHERE id = ?1",
            params![
                book_id,
                cfi,
                clamped_frac,
                page.max(0),
                total_pages.max(0),
                chapter,
                add_seconds.max(0),
                status,
                now_ms,
            ],
        )?;
        if add_seconds > 0 {
            let title: String = self
                .conn
                .query_row(
                    "SELECT title FROM books WHERE id = ?1",
                    params![book_id],
                    |r| r.get(0),
                )
                .optional()?
                .unwrap_or_default();
            let _ = self.record_study_heartbeat(
                "book",
                book_id,
                book_id,
                &title,
                &title,
                add_seconds as f64,
                false,
                now_ms,
            );
        }
        Ok(())
    }

    pub fn list_books(&self) -> Result<Vec<BookItem>> {
        let mut stmt = self.conn.prepare(
            "SELECT b.id, b.file_path, b.file_name, b.format, b.file_size, b.file_hash,
                    b.title, b.author, b.language, b.cover_path, b.status,
                    b.progress_fraction, b.last_cfi, b.last_page, b.total_pages, b.current_chapter,
                    b.reading_seconds, b.is_starter, b.starter_id, b.linked_only, b.source_tag,
                    b.added_at, b.last_read_at,
                    b.description, b.tags, b.publisher, b.isbn, b.rating, b.audio_path,
                    b.sync_status, b.remote_path, b.meta_updated_at,
                    (SELECT COUNT(*) FROM highlights h WHERE h.source_id = b.id) AS hl_count
             FROM books b
             ORDER BY CASE WHEN b.last_read_at > 0 THEN 0 ELSE 1 END, b.last_read_at DESC, b.added_at DESC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(BookItem {
                id: r.get(0)?,
                file_path: r.get(1)?,
                file_name: r.get(2)?,
                format: r.get(3)?,
                file_size: r.get(4)?,
                file_hash: r.get(5)?,
                title: r.get(6)?,
                author: r.get(7)?,
                language: r.get(8)?,
                cover_path: r.get(9)?,
                status: r.get(10)?,
                progress_fraction: r.get(11)?,
                last_cfi: r.get(12)?,
                last_page: r.get(13)?,
                total_pages: r.get(14)?,
                current_chapter: r.get(15)?,
                reading_seconds: r.get(16)?,
                is_starter: r.get::<_, i64>(17)? != 0,
                starter_id: r.get(18)?,
                linked_only: r.get::<_, i64>(19)? != 0,
                source_tag: r.get(20)?,
                added_at: r.get(21)?,
                last_read_at: r.get(22)?,
                description: r.get(23)?,
                tags: r.get(24)?,
                publisher: r.get(25)?,
                isbn: r.get(26)?,
                rating: r.get(27)?,
                audio_path: r.get(28)?,
                sync_status: r.get(29)?,
                remote_path: r.get(30)?,
                meta_updated_at: r.get(31)?,
                highlight_count: r.get(32)?,
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn remove_book(&self, book_id: &str) -> Result<()> {
        self.conn
            .execute("DELETE FROM books WHERE id = ?1", params![book_id])?;
        self.conn.execute(
            "DELETE FROM book_bookmarks WHERE book_id = ?1",
            params![book_id],
        )?;
        Ok(())
    }

    pub fn upsert_book_bookmark(&self, bm: &BookBookmark) -> Result<()> {
        self.conn.execute(
            "INSERT INTO book_bookmarks(id, book_id, label, cfi, page, fraction, chapter, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
             ON CONFLICT(id) DO UPDATE SET
               label = excluded.label,
               cfi = excluded.cfi,
               page = excluded.page,
               fraction = excluded.fraction,
               chapter = excluded.chapter",
            params![
                bm.id,
                bm.book_id,
                bm.label,
                bm.cfi,
                bm.page,
                bm.fraction,
                bm.chapter,
                bm.created_at
            ],
        )?;
        Ok(())
    }

    pub fn list_book_bookmarks(&self, book_id: &str) -> Result<Vec<BookBookmark>> {
        let mut stmt = self.conn.prepare(
            "SELECT id, book_id, label, cfi, page, fraction, chapter, created_at
             FROM book_bookmarks WHERE book_id = ?1 ORDER BY created_at DESC",
        )?;
        let rows = stmt.query_map(params![book_id], |r| {
            Ok(BookBookmark {
                id: r.get(0)?,
                book_id: r.get(1)?,
                label: r.get(2)?,
                cfi: r.get(3)?,
                page: r.get(4)?,
                fraction: r.get(5)?,
                chapter: r.get(6)?,
                created_at: r.get(7)?,
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    // ── Highlights & Annotations ─────────────────────────────────────────────

    pub fn add_highlight(
        &self,
        source_kind: &str,
        source_id: &str,
        source_title: &str,
        source_author: &str,
        source_url: &str,
        quote_orig: &str,
        note: &str,
        color: &str,
        time_label: &str,
        now_ms: i64,
    ) -> Result<HighlightItem> {
        let q = quote_orig.trim();
        let n = note.trim();
        if q.is_empty() && n.is_empty() {
            return Err(anyhow!("金句与批注内容不能同时为空"));
        }
        let (norm_color, clean_note) = clean_highlight_color_and_note(color, n);
        let id = format!("hl:{now_ms}:{}", sha256_short(&format!("{source_id}|{q}|{clean_note}|{now_ms}")));
        let item = HighlightItem {
            id,
            source_kind: if source_kind.trim().is_empty() {
                "article".to_string()
            } else {
                source_kind.trim().to_string()
            },
            source_id: source_id.to_string(),
            source_title: if source_title.trim().is_empty() {
                "未命名来源".to_string()
            } else {
                source_title.trim().to_string()
            },
            source_author: source_author.trim().to_string(),
            source_url: source_url.trim().to_string(),
            quote_orig: q.to_string(),
            quote_zh: String::new(),
            note: clean_note,
            time_label: time_label.trim().to_string(),
            timestamp_sec: None,
            created_at: now_ms,
            color: norm_color.to_string(),
            tags: Vec::new(),
            anchor_json: "{}".to_string(),
            position_order: 0.0,
            external_id: String::new(),
        };
        self.upsert_highlight(&item)?;
        Ok(item)
    }

    pub fn upsert_highlight(&self, item: &HighlightItem) -> Result<()> {
        let _ = self.clear_tombstone("highlight", &item.id);
        let (norm_color, clean_note) = clean_highlight_color_and_note(&item.color, &item.note);
        let tags_json = serde_json::to_string(&item.tags).unwrap_or_else(|_| "[]".to_string());
        self.conn.execute(
            "INSERT INTO highlights (
                id, source_kind, source_id, source_title, source_author, source_url,
                quote_orig, quote_zh, note, time_label, timestamp_sec, created_at,
                color, tags_json, anchor_json, position_order, external_id
             ) VALUES (
                ?1, ?2, ?3, ?4, ?5, ?6,
                ?7, ?8, ?9, ?10, ?11, ?12,
                ?13, ?14, ?15, ?16, ?17
             ) ON CONFLICT(id) DO UPDATE SET
                quote_zh = CASE WHEN excluded.quote_zh != '' THEN excluded.quote_zh ELSE highlights.quote_zh END,
                note = excluded.note,
                color = excluded.color,
                tags_json = excluded.tags_json",
            params![
                item.id,
                item.source_kind,
                item.source_id,
                item.source_title,
                item.source_author,
                item.source_url,
                item.quote_orig,
                item.quote_zh,
                clean_note,
                item.time_label,
                item.timestamp_sec,
                item.created_at,
                norm_color,
                tags_json,
                if item.anchor_json.is_empty() { "{}" } else { &item.anchor_json },
                item.position_order,
                item.external_id,
            ],
        )?;
        Ok(())
    }

    pub fn list_highlights(
        &self,
        source_kind: Option<&str>,
        source_id: Option<&str>,
    ) -> Result<Vec<HighlightItem>> {
        let mut sql = String::from(
            "SELECT id, source_kind, source_id, source_title, source_author, source_url,
                    quote_orig, quote_zh, note, time_label, timestamp_sec, created_at,
                    color, tags_json, anchor_json, position_order, external_id
             FROM highlights WHERE 1=1",
        );
        let mut binds: Vec<String> = Vec::new();
        if let Some(k) = source_kind.filter(|s| !s.trim().is_empty()) {
            sql.push_str(" AND source_kind = ?");
            binds.push(k.trim().to_string());
        }
        if let Some(sid) = source_id.filter(|s| !s.trim().is_empty()) {
            sql.push_str(" AND source_id = ?");
            binds.push(sid.trim().to_string());
        }
        sql.push_str(" ORDER BY created_at DESC LIMIT 500");

        let mut stmt = self.conn.prepare(&sql)?;
        let rows = stmt.query_map(rusqlite::params_from_iter(binds.iter()), |r| {
            let tags_raw: String = r.get(13)?;
            let tags: Vec<String> = serde_json::from_str(&tags_raw).unwrap_or_default();
            Ok(HighlightItem {
                id: r.get(0)?,
                source_kind: r.get(1)?,
                source_id: r.get(2)?,
                source_title: r.get(3)?,
                source_author: r.get(4)?,
                source_url: r.get(5)?,
                quote_orig: r.get(6)?,
                quote_zh: r.get(7)?,
                note: r.get(8)?,
                time_label: r.get(9)?,
                timestamp_sec: r.get(10)?,
                created_at: r.get(11)?,
                color: r.get(12)?,
                tags,
                anchor_json: r.get(14)?,
                position_order: r.get(15)?,
                external_id: r.get(16)?,
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn delete_highlight(&self, id: &str, now_ms: i64) -> Result<()> {
        self.conn
            .execute("DELETE FROM highlights WHERE id = ?1", params![id])?;
        self.record_tombstone("highlight", id, now_ms)?;
        Ok(())
    }

    pub fn export_highlights_markdown(&self) -> Result<String> {
        let items = self.list_highlights(None, None)?;
        let mut md = String::from("# Sip · 细品笔记库\n\n");
        for h in items {
            md.push_str(&format!("## {}\n", h.source_title));
            if !h.source_author.is_empty() {
                md.push_str(&format!("- 来源：{}\n", h.source_author));
            }
            if !h.time_label.is_empty() {
                md.push_str(&format!("- 位置：`{}`\n", h.time_label));
            }
            if !h.source_url.is_empty() {
                md.push_str(&format!("- 链接：{}\n", h.source_url));
            }
            md.push('\n');
            if !h.quote_orig.is_empty() {
                md.push_str(&format!("> {}\n", h.quote_orig.replace('\n', "\n> ")));
            }
            if !h.note.is_empty() {
                md.push_str(&format!("\n**思考笔记**：{}\n", h.note));
            }
            md.push_str("\n---\n\n");
        }
        Ok(md)
    }

    // ── Vocabulary & FSRS-5 ──────────────────────────────────────────────────

    pub fn upsert_word(
        &self,
        word: &str,
        context: &str,
        meaning: &str,
        now_ms: i64,
    ) -> Result<VocabCardRow> {
        self.upsert_word_with_meta(word, context, meaning, "", "", now_ms)
    }

    pub fn upsert_word_with_meta(
        &self,
        word: &str,
        context: &str,
        meaning: &str,
        ipa: &str,
        tag: &str,
        now_ms: i64,
    ) -> Result<VocabCardRow> {
        let normalized = word.trim().to_lowercase();
        if normalized.is_empty() {
            return Err(anyhow!("单词不能为空"));
        }
        let existing: Option<(i64, String, String, String)> = self
            .conn
            .query_row(
                "SELECT created_at, card_json, ipa, tag FROM vocabulary_cards WHERE word = ?1",
                params![normalized],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .optional()?;
        let (created_at, card, merged_ipa, merged_tag) = match existing {
            Some((created, json, old_ipa, old_tag)) => (
                created,
                serde_json::from_str::<SavedCard>(&json)
                    .unwrap_or_else(|_| create_empty_card(now_ms)),
                if ipa.is_empty() { old_ipa } else { ipa.to_string() },
                if tag.is_empty() { old_tag } else { tag.to_string() },
            ),
            None => (
                now_ms,
                create_empty_card(now_ms),
                ipa.to_string(),
                tag.to_string(),
            ),
        };
        self.upsert_word_full(
            &normalized,
            context,
            meaning,
            &merged_ipa,
            &merged_tag,
            created_at,
            &card,
        )
    }

    pub fn upsert_word_full(
        &self,
        word: &str,
        context: &str,
        meaning: &str,
        ipa: &str,
        tag: &str,
        created_at: i64,
        card: &SavedCard,
    ) -> Result<VocabCardRow> {
        let normalized = word.trim().to_lowercase();
        if normalized.is_empty() {
            return Err(anyhow!("单词不能为空"));
        }
        let _ = self.clear_tombstone("vocab", &normalized);
        let card_json = serde_json::to_string(card)?;
        self.conn.execute(
            "INSERT INTO vocabulary_cards(word, context, meaning, ipa, tag, created_at, due_at, card_json)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
             ON CONFLICT(word) DO UPDATE SET
               context = CASE WHEN excluded.context != '' THEN excluded.context ELSE vocabulary_cards.context END,
               meaning = CASE WHEN excluded.meaning != '' THEN excluded.meaning ELSE vocabulary_cards.meaning END,
               ipa = CASE WHEN excluded.ipa != '' THEN excluded.ipa ELSE vocabulary_cards.ipa END,
               tag = CASE WHEN excluded.tag != '' THEN excluded.tag ELSE vocabulary_cards.tag END,
               due_at = excluded.due_at,
               card_json = excluded.card_json",
            params![normalized, context, meaning, ipa, tag, created_at, card.due, card_json],
        )?;
        let (final_ctx, final_meaning, final_ipa, final_tag): (String, String, String, String) = self
            .conn
            .query_row(
                "SELECT context, meaning, ipa, tag FROM vocabulary_cards WHERE word = ?1",
                params![normalized],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )?;
        Ok(VocabCardRow {
            word: normalized,
            context: final_ctx,
            meaning: final_meaning,
            ipa: final_ipa,
            tag: final_tag,
            created_at,
            card: card.clone(),
        })
    }

    pub fn review_word(&self, word: &str, grade: u8, now_ms: i64) -> Result<VocabCardRow> {
        let normalized = word.trim().to_lowercase();
        let (context, meaning, ipa, tag, created_at, card_json): (
            String,
            String,
            String,
            String,
            i64,
            String,
        ) = self
            .conn
            .query_row(
                "SELECT context, meaning, ipa, tag, created_at, card_json FROM vocabulary_cards WHERE word = ?1",
                params![normalized],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?, r.get(5)?)),
            )
            .optional()?
            .ok_or_else(|| anyhow!("生词不存在：{normalized}"))?;
        let current: SavedCard = serde_json::from_str(&card_json)?;
        let next = schedule_next(&current, now_ms, grade);
        let next_json = serde_json::to_string(&next)?;
        self.conn.execute(
            "UPDATE vocabulary_cards SET due_at = ?1, card_json = ?2 WHERE word = ?3",
            params![next.due, next_json, normalized],
        )?;
        let _ = self.record_study_heartbeat(
            "vocab",
            &normalized,
            "vocab",
            "FSRS-5 生词复习",
            &normalized,
            18.0,
            true,
            now_ms,
        );
        Ok(VocabCardRow {
            word: normalized,
            context,
            meaning,
            ipa,
            tag,
            created_at,
            card: next,
        })
    }

    pub fn list_words(&self) -> Result<Vec<VocabCardRow>> {
        let mut stmt = self.conn.prepare(
            "SELECT word, context, meaning, ipa, tag, created_at, card_json
             FROM vocabulary_cards
             ORDER BY due_at ASC, created_at DESC",
        )?;
        let rows = stmt.query_map([], |row| {
            let card_json: String = row.get(6)?;
            let card = serde_json::from_str::<SavedCard>(&card_json)
                .unwrap_or_else(|_| create_empty_card(0));
            Ok(VocabCardRow {
                word: row.get(0)?,
                context: row.get(1)?,
                meaning: row.get(2)?,
                ipa: row.get(3)?,
                tag: row.get(4)?,
                created_at: row.get(5)?,
                card,
            })
        })?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn delete_word(&self, word: &str) -> Result<()> {
        let now_ms = chrono::Utc::now().timestamp_millis();
        self.delete_word_with_tombstone(word, now_ms)
    }

    pub fn delete_word_with_tombstone(&self, word: &str, deleted_at: i64) -> Result<()> {
        let norm = word.trim().to_lowercase();
        self.conn.execute(
            "DELETE FROM vocabulary_cards WHERE word = ?1",
            params![norm],
        )?;
        self.record_tombstone("vocab", &norm, deleted_at)?;
        Ok(())
    }

    pub fn export_words_csv(&self) -> Result<String> {
        let cell = |s: &str| {
            if s.contains([',', '"', '\n']) {
                format!("\"{}\"", s.replace('"', "\"\""))
            } else {
                s.to_string()
            }
        };
        let mut rows = vec!["Word,IPA,Meaning,Tag,Context,ScheduledDays,Reps".to_string()];
        for w in self.list_words()? {
            rows.push(
                [
                    w.word,
                    w.ipa,
                    w.meaning.replace('\n', " "),
                    w.tag,
                    w.context.replace('\n', " "),
                    w.card.scheduled_days.to_string(),
                    w.card.reps.to_string(),
                ]
                .iter()
                .map(|s| cell(s))
                .collect::<Vec<_>>()
                .join(","),
            );
        }
        Ok(format!("\u{FEFF}{}\n", rows.join("\n")))
    }

    // ── Cross-Modal Learning Analytics (study_pulse) ─────────────────────────

    #[allow(clippy::too_many_arguments)]
    pub fn record_study_heartbeat(
        &self,
        modality: &str,
        item_id: &str,
        source_id: &str,
        source_title: &str,
        item_title: &str,
        seconds: f64,
        foreign_flag: bool,
        now_ms: i64,
    ) -> Result<()> {
        let clamped = seconds.clamp(0.0, 600.0);
        if item_id.trim().is_empty() || clamped < 1.0 {
            return Ok(());
        }
        let dt = Local
            .timestamp_millis_opt(now_ms)
            .single()
            .unwrap_or_else(Local::now);
        let day = dt.format("%Y-%m-%d").to_string();
        let hour = dt.hour() as i64;
        self.conn.execute(
            "INSERT INTO study_pulse(day, hour, modality, item_id, source_id, source_title, item_title, seconds, foreign_flag, translated_flag)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, 0)
             ON CONFLICT(day, hour, modality, item_id) DO UPDATE SET
               seconds = seconds + excluded.seconds,
               source_title = CASE WHEN excluded.source_title != '' THEN excluded.source_title ELSE study_pulse.source_title END,
               item_title = CASE WHEN excluded.item_title != '' THEN excluded.item_title ELSE study_pulse.item_title END,
               foreign_flag = MAX(foreign_flag, excluded.foreign_flag)",
            params![
                day,
                hour,
                modality.trim(),
                item_id.trim(),
                source_id.trim(),
                source_title.trim(),
                item_title.trim(),
                clamped,
                if foreign_flag { 1 } else { 0 },
            ],
        )?;
        Ok(())
    }

    pub fn get_stats_overview(&self, range: &str, now_ms: i64) -> Result<StatsOverview> {
        let today = Local
            .timestamp_millis_opt(now_ms)
            .single()
            .unwrap_or_else(Local::now)
            .date_naive();
        let span_days: i64 = match range {
            "week" => 7,
            "month" => 30,
            "year" => 365,
            _ => 3650,
        };
        let since = (today - chrono::Duration::days((span_days - 1).max(0)))
            .format("%Y-%m-%d")
            .to_string();

        let mut by_day: BTreeMap<String, StudyDayStat> = BTreeMap::new();
        let mut active_days: HashSet<String> = HashSet::new();

        // 1. Heartbeats from study_pulse
        let mut stmt = self.conn.prepare(
            "SELECT day, modality, SUM(seconds) FROM study_pulse GROUP BY day, modality ORDER BY day ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, f64>(2)?,
            ))
        })?;
        for r in rows {
            let (day, modality, secs) = r?;
            let entry = by_day.entry(day.clone()).or_insert_with(|| StudyDayStat {
                day: day.clone(),
                ..Default::default()
            });
            match modality.as_str() {
                "book" => entry.book_seconds += secs,
                "media" => entry.media_seconds += secs,
                "vocab" => entry.vocab_seconds += secs,
                _ => entry.article_seconds += secs,
            }
            entry.total_seconds += secs;
        }

        // 2. Fold read_state baseline (120s per read article on days without explicit article heartbeat)
        let mut read_stmt = self
            .conn
            .prepare("SELECT read_at FROM read_state WHERE read_at > 0")?;
        let read_rows = read_stmt.query_map([], |r| r.get::<_, i64>(0))?;
        let mut read_per_day: BTreeMap<String, i64> = BTreeMap::new();
        for ts_res in read_rows {
            let ts = ts_res?;
            if let Some(dt) = Local.timestamp_millis_opt(ts).single() {
                *read_per_day
                    .entry(dt.format("%Y-%m-%d").to_string())
                    .or_insert(0) += 1;
            }
        }
        for (day, cnt) in read_per_day {
            let entry = by_day.entry(day.clone()).or_insert_with(|| StudyDayStat {
                day,
                ..Default::default()
            });
            let est = (cnt as f64) * 120.0;
            if entry.article_seconds < est {
                let diff = est - entry.article_seconds;
                entry.article_seconds = est;
                entry.total_seconds += diff;
            }
        }

        for (day, stat) in &by_day {
            if stat.total_seconds >= 60.0 {
                active_days.insert(day.clone());
            }
        }

        let (current_streak_days, best_streak_days) = compute_streaks(&active_days, today);

        let mut total_seconds = 0.0;
        let mut article_seconds = 0.0;
        let mut book_seconds = 0.0;
        let mut media_seconds = 0.0;
        let mut vocab_seconds = 0.0;
        let mut daily = Vec::new();

        for (day, stat) in &by_day {
            if day.as_str() >= since.as_str() {
                total_seconds += stat.total_seconds;
                article_seconds += stat.article_seconds;
                book_seconds += stat.book_seconds;
                media_seconds += stat.media_seconds;
                vocab_seconds += stat.vocab_seconds;
                daily.push(stat.clone());
            }
        }

        let articles_read_count: i64 = self
            .conn
            .query_row("SELECT COUNT(*) FROM read_state", [], |r| r.get(0))
            .unwrap_or(0);
        let bookmarks_count: i64 = self
            .conn
            .query_row("SELECT COUNT(*) FROM bookmarks", [], |r| r.get(0))
            .unwrap_or(0);
        let books_total_count: i64 = self
            .conn
            .query_row("SELECT COUNT(*) FROM books", [], |r| r.get(0))
            .unwrap_or(0);
        let books_finished_count: i64 = self
            .conn
            .query_row(
                "SELECT COUNT(*) FROM books WHERE status = 'finished' OR progress_fraction >= 0.95",
                [],
                |r| r.get(0),
            )
            .unwrap_or(0);
        let highlights_count: i64 = self
            .conn
            .query_row("SELECT COUNT(*) FROM highlights", [], |r| r.get(0))
            .unwrap_or(0);

        let words = self.list_words()?;
        let vocab_total_count = words.len() as i64;
        let vocab_due_count = words
            .iter()
            .filter(|w| w.card.state == 0 || w.card.due <= now_ms)
            .count() as i64;
        let vocab_mastered_count = words
            .iter()
            .filter(|w| w.card.state == 2 && w.card.scheduled_days >= 21)
            .count() as i64;

        Ok(StatsOverview {
            range: range.to_string(),
            total_seconds,
            article_seconds,
            book_seconds,
            media_seconds,
            vocab_seconds,
            current_streak_days,
            best_streak_days,
            active_days_count: active_days.len(),
            articles_read_count,
            bookmarks_count,
            books_total_count,
            books_finished_count,
            highlights_count,
            vocab_total_count,
            vocab_due_count,
            vocab_mastered_count,
            daily,
        })
    }
}

fn compute_streaks(active_days: &HashSet<String>, today: NaiveDate) -> (i64, i64) {
    let mut current = 0i64;
    let mut cursor = today;
    for step in 0..3650 {
        let key = cursor.format("%Y-%m-%d").to_string();
        if active_days.contains(&key) {
            current += 1;
        } else if step > 0 {
            break;
        }
        cursor -= chrono::Duration::days(1);
    }

    let mut sorted: Vec<NaiveDate> = active_days
        .iter()
        .filter_map(|s| NaiveDate::parse_from_str(s, "%Y-%m-%d").ok())
        .collect();
    sorted.sort();
    let mut best = 0i64;
    let mut run = 0i64;
    let mut prev: Option<NaiveDate> = None;
    for d in sorted {
        run = match prev {
            Some(p) if d == p + chrono::Duration::days(1) => run + 1,
            _ => 1,
        };
        best = best.max(run);
        prev = Some(d);
    }
    (current, best)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::sync::{export_local_sync_bundle, merge_remote_sync_bundle};

    #[test]
    fn store_persists_feeds_articles_search_and_fsrs_vocab() {
        let mut store = SipStore::open_in_memory().unwrap();
        let feed = PersonalFeed {
            id: "feed:1".into(),
            title: "Rust Blog".into(),
            url: "https://blog.rust-lang.org/feed.xml".into(),
            group_name: "技术".into(),
            created_at: 1000,
            ..Default::default()
        };
        store.upsert_feed(&feed).unwrap();
        assert_eq!(store.list_feeds().unwrap().len(), 1);

        let articles = vec![RssArticle {
            id: "local:a1".into(),
            source_id: "feed:1".into(),
            source_name: "Rust Blog".into(),
            origin: "personal".into(),
            title: "Announcing Rust 1.85".into(),
            summary: "Async closures and edition 2024".into(),
            link: "https://blog.rust-lang.org/2025/02/20/Rust-1.85.0.html".into(),
            published_ts: 2000,
            content_html: Some("<p>Rust 2024 edition brings async closures.</p>".into()),
            ..Default::default()
        }];
        assert_eq!(store.upsert_articles(&articles, 2000).unwrap(), 1);

        let hits = store.search_articles("async", 10).unwrap();
        assert_eq!(hits.len(), 1);
        let short_hits = store.search_articles("1.85", 10).unwrap();
        assert_eq!(short_hits.len(), 1);

        store.set_bookmark("local:a1", true, 3000).unwrap();
        let saved = store.list_articles(None, true, 10).unwrap();
        assert_eq!(saved.len(), 1);
        assert!(saved[0].is_bookmarked);

        let w = store
            .upsert_word("Serendipity", "pure serendipity", "意外好运", 5000)
            .unwrap();
        assert_eq!(w.word, "serendipity");
        assert_eq!(w.card.state, 0);

        let reviewed = store.review_word("serendipity", 4, 5000).unwrap();
        assert_eq!(reviewed.card.state, 2);
        assert!(reviewed.card.scheduled_days >= 1);
    }

    #[test]
    fn store_tracks_books_highlights_stats_and_multi_device_sync_merge() {
        let now = 1_760_000_000_000i64;
        let mut device_a = SipStore::open_in_memory().unwrap();
        let mut device_b = SipStore::open_in_memory().unwrap();

        // Device A adds a book, progress, highlight, feed, and word
        let book = BookItem {
            id: "book:1".into(),
            file_path: "content://books/1.epub".into(),
            file_name: "1.epub".into(),
            format: "epub".into(),
            title: "Local-First Software".into(),
            author: "Martin Kleppmann".into(),
            added_at: now,
            ..Default::default()
        };
        device_a.upsert_book(&book).unwrap();
        device_a
            .update_book_progress("book:1", "cfi/2", 0.5, 5, 10, "Chapter 2", 300, now)
            .unwrap();
        assert_eq!(device_a.list_books().unwrap()[0].status, "reading");

        let hl = device_a
            .add_highlight(
                "article",
                "art:1",
                "Ink & Switch",
                "Kleppmann",
                "https://inkandswitch.com",
                "Your data belongs on your device.",
                "[color:emerald] 核心理念",
                "green",
                "",
                now,
            )
            .unwrap();
        assert_eq!(hl.color, "emerald");
        assert_eq!(hl.note, "核心理念");
        assert!(device_a
            .export_highlights_markdown()
            .unwrap()
            .contains("Your data belongs on your device."));

        device_a
            .upsert_feed(&PersonalFeed {
                id: "feed:ink".into(),
                title: "Ink & Switch".into(),
                url: "https://www.inkandswitch.com/index.xml".into(),
                group_name: "Research".into(),
                created_at: now,
                updated_at: now,
                ..Default::default()
            })
            .unwrap();
        device_a.mark_read("art:1", now).unwrap();
        device_a
            .upsert_word_with_meta("ephemeral", "ephemeral cloud", "短暂的", "ɪˈfemərəl", "GRE", now)
            .unwrap();

        let stats = device_a.get_stats_overview("month", now).unwrap();
        assert!(stats.book_seconds >= 300.0);
        assert!(stats.article_seconds >= 120.0);
        assert_eq!(stats.highlights_count, 1);
        assert_eq!(stats.books_total_count, 1);

        // Device B merges Device A's sync bundle
        let bundle_a = export_local_sync_bundle(&device_a, now).unwrap();
        let report = merge_remote_sync_bundle(&mut device_b, &bundle_a, now + 1000).unwrap();
        assert_eq!(report.subscriptions_synced, 1);
        assert_eq!(report.highlights_synced, 1);
        assert_eq!(report.vocab_synced, 1);
        assert!(report.reading_state_synced >= 1);
        assert_eq!(device_b.list_feeds().unwrap().len(), 1);
        assert_eq!(device_b.list_highlights(None, None).unwrap().len(), 1);
        assert_eq!(device_b.list_words().unwrap()[0].ipa, "ɪˈfemərəl");

        // Device B deletes feed -> tombstone propagates back to Device A
        device_b
            .remove_feed_with_tombstone("feed:ink", now + 5000)
            .unwrap();
        let bundle_b = export_local_sync_bundle(&device_b, now + 5000).unwrap();
        merge_remote_sync_bundle(&mut device_a, &bundle_b, now + 6000).unwrap();
        assert!(device_a.list_feeds().unwrap().is_empty());
    }
}

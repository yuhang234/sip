//! Cross-platform SQLite persistence layer for Sip (desktop-compatible schema + FTS5 + FSRS).
use crate::fsrs::{create_empty_card, schedule_next, SavedCard};
use crate::model::{PersonalFeed, RssArticle};
use anyhow::{anyhow, Result};
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use std::path::Path;

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VocabCardRow {
    pub word: String,
    pub context: String,
    pub meaning: String,
    pub created_at: i64,
    pub card: SavedCard,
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
                bookmarked_at INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS vocabulary_cards (
                word TEXT PRIMARY KEY,
                context TEXT NOT NULL DEFAULT '',
                meaning TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                due_at INTEGER NOT NULL,
                card_json TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_articles_ts ON articles(published_ts DESC, fetched_at DESC);
            CREATE INDEX IF NOT EXISTS idx_articles_source ON articles(source_id, published_ts DESC);
            CREATE INDEX IF NOT EXISTS idx_vocab_due ON vocabulary_cards(due_at ASC, created_at DESC);
            ",
        )?;

        let store = Self { conn };
        store.ensure_fts5()?;
        Ok(store)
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

    pub fn upsert_feed(&self, feed: &PersonalFeed) -> Result<()> {
        self.conn.execute(
            "INSERT INTO personal_feeds(id, title, url, group_name, site_url, updated_at, last_error, feed_kind, platform, handle, avatar_url, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)
             ON CONFLICT(url) DO UPDATE SET
               title = excluded.title,
               group_name = CASE WHEN excluded.group_name != '' THEN excluded.group_name ELSE personal_feeds.group_name END,
               site_url = COALESCE(excluded.site_url, personal_feeds.site_url),
               updated_at = excluded.updated_at,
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
        self.conn
            .execute("DELETE FROM personal_feeds WHERE id = ?1", params![feed_id])?;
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
                   summary = excluded.summary,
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
                    CASE WHEN b.article_id IS NOT NULL THEN 1 ELSE 0 END AS is_bookmarked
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
                    CASE WHEN b.article_id IS NOT NULL THEN 1 ELSE 0 END AS is_bookmarked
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
                    CASE WHEN b.article_id IS NOT NULL THEN 1 ELSE 0 END AS is_bookmarked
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
            "INSERT OR IGNORE INTO read_state(article_id, read_at) VALUES (?1, ?2)",
            params![article_id, read_at],
        )?;
        Ok(())
    }

    pub fn set_bookmark(&self, article_id: &str, bookmarked: bool, now_ms: i64) -> Result<()> {
        if bookmarked {
            self.conn.execute(
                "INSERT OR REPLACE INTO bookmarks(article_id, bookmarked_at) VALUES (?1, ?2)",
                params![article_id, now_ms],
            )?;
        } else {
            self.conn.execute(
                "DELETE FROM bookmarks WHERE article_id = ?1",
                params![article_id],
            )?;
        }
        Ok(())
    }

    pub fn upsert_word(&self, word: &str, context: &str, meaning: &str, now_ms: i64) -> Result<VocabCardRow> {
        let normalized = word.trim().to_lowercase();
        if normalized.is_empty() {
            return Err(anyhow!("单词不能为空"));
        }
        let existing: Option<(i64, String)> = self
            .conn
            .query_row(
                "SELECT created_at, card_json FROM vocabulary_cards WHERE word = ?1",
                params![normalized],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        let (created_at, card) = match existing {
            Some((created, json)) => (
                created,
                serde_json::from_str::<SavedCard>(&json).unwrap_or_else(|_| create_empty_card(now_ms)),
            ),
            None => (now_ms, create_empty_card(now_ms)),
        };
        let card_json = serde_json::to_string(&card)?;
        self.conn.execute(
            "INSERT INTO vocabulary_cards(word, context, meaning, created_at, due_at, card_json)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(word) DO UPDATE SET
               context = CASE WHEN excluded.context != '' THEN excluded.context ELSE vocabulary_cards.context END,
               meaning = CASE WHEN excluded.meaning != '' THEN excluded.meaning ELSE vocabulary_cards.meaning END",
            params![normalized, context, meaning, created_at, card.due, card_json],
        )?;
        Ok(VocabCardRow {
            word: normalized,
            context: context.to_string(),
            meaning: meaning.to_string(),
            created_at,
            card,
        })
    }

    pub fn review_word(&self, word: &str, grade: u8, now_ms: i64) -> Result<VocabCardRow> {
        let normalized = word.trim().to_lowercase();
        let (context, meaning, created_at, card_json): (String, String, i64, String) = self
            .conn
            .query_row(
                "SELECT context, meaning, created_at, card_json FROM vocabulary_cards WHERE word = ?1",
                params![normalized],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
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
        Ok(VocabCardRow {
            word: normalized,
            context,
            meaning,
            created_at,
            card: next,
        })
    }

    pub fn list_words(&self) -> Result<Vec<VocabCardRow>> {
        let mut stmt = self.conn.prepare(
            "SELECT word, context, meaning, created_at, card_json
             FROM vocabulary_cards
             ORDER BY due_at ASC, created_at DESC",
        )?;
        let rows = stmt.query_map([], |row| {
            let card_json: String = row.get(4)?;
            let card = serde_json::from_str::<SavedCard>(&card_json)
                .unwrap_or_else(|_| create_empty_card(0));
            Ok(VocabCardRow {
                word: row.get(0)?,
                context: row.get(1)?,
                meaning: row.get(2)?,
                created_at: row.get(3)?,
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
        self.conn.execute(
            "DELETE FROM vocabulary_cards WHERE word = ?1",
            params![word.trim().to_lowercase()],
        )?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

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

        let w = store.upsert_word("Serendipity", "pure serendipity", "意外好运", 5000).unwrap();
        assert_eq!(w.word, "serendipity");
        assert_eq!(w.card.state, 0);

        let reviewed = store.review_word("serendipity", 4, 5000).unwrap();
        assert_eq!(reviewed.card.state, 2);
        assert!(reviewed.card.scheduled_days >= 1);
    }
}

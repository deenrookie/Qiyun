use super::*;
use std::collections::{BTreeMap, BTreeSet};
#[derive(Default)]
struct Book {
    title: String,
    photos: usize,
    videos: usize,
    favorites: usize,
    days: BTreeSet<String>,
    places: BTreeSet<String>,
    picks: BTreeMap<String, (i64, String)>,
}
impl Book {
    fn add(
        &mut self,
        name: String,
        slot: &str,
        day: &str,
        place: &str,
        id: &str,
        score: i64,
        image: bool,
        starred: bool,
    ) {
        self.title = name;
        self.days.insert(day.to_owned());
        if !place.is_empty() {
            self.places.insert(place.to_owned());
        }
        self.favorites += starred as usize;
        if !image {
            self.videos += 1;
            return;
        }
        self.photos += 1;
        if self.picks.get(slot).is_none_or(|(s, _)| score > *s) {
            self.picks.insert(slot.to_owned(), (score, id.to_owned()));
        }
    }
    fn slides(&self) -> Vec<&str> {
        let n = self.picks.len();
        let all = self
            .picks
            .values()
            .map(|(_, id)| id.as_str())
            .collect::<Vec<_>>();
        if n <= 18 {
            return all;
        }
        (0..18).map(|i| all[i * (n - 1) / 17]).collect()
    }
}
fn books(c: &Connection, u: i64, v: &Value) -> Result<BTreeMap<String, Book>> {
    let offset = v["utcMinutes"].as_i64().unwrap_or(0).clamp(-720, 840) * 60;
    let mut out = BTreeMap::<String, Book>::new();
    let mut stmt=c.prepare("SELECT f.id,date(coalesce(d.shot,f.created)+?2,'unixepoch'),f.kind='image',f.starred,CAST(10*coalesce(m.quality,0) AS INTEGER)+10000*f.starred,CASE WHEN json_extract(nullif(d.meta,''),'$.lat') IS NOT NULL THEN printf('%.1f/%.1f',json_extract(d.meta,'$.lat'),json_extract(d.meta,'$.lon')) ELSE '' END
 FROM files f LEFT JOIN details d ON d.file=f.id LEFT JOIN metrics m ON m.file=f.id WHERE f.uid=?1 AND f.ready=1 AND f.trash=0 AND f.kind IN ('image','video') ORDER BY coalesce(d.shot,f.created),f.rowid")?;
    let mut rows = stmt.query(params![u, offset])?;
    while let Some(row) = rows.next()? {
        let Some(day) = row.get::<_, Option<String>>(1)? else {
            continue;
        };
        if day.len() != 10 {
            continue;
        }
        let id: String = row.get(0)?;
        let year = &day[..4];
        let month = day[5..7].parse::<usize>()?;
        let image: bool = row.get(2)?;
        let star: bool = row.get(3)?;
        let score: i64 = row.get(4)?;
        let place: String = row.get(5)?;
        let annual = out.entry(format!("{year}-year")).or_default();
        annual.add(
            format!("{year} 年度回顾"),
            &day[..7],
            &day,
            &place,
            &id,
            score,
            image,
            star,
        );
        let quarter = (month - 1) / 3;
        let title = ["新年序曲", "春末夏初", "盛夏光影", "岁末拾光"][quarter];
        out.entry(format!("{year}-q{quarter}")).or_default().add(
            format!("{year} · {title}"),
            &day,
            &day,
            &place,
            &id,
            score,
            image,
            star,
        );
        if star && image {
            out.entry(format!("{year}-stars")).or_default().add(
                format!("{year} · 特别喜欢"),
                &day,
                &day,
                &place,
                &id,
                score,
                true,
                star,
            );
        }
        if !place.is_empty() && image {
            out.entry(format!("{}-places", &day[..7])).or_default().add(
                format!("{year} 年 {month} 月 · 足迹"),
                &place,
                &day,
                &place,
                &id,
                score,
                true,
                star,
            );
        }
    }
    out.retain(|key, b| b.photos > 0 && (key.ends_with("year") || b.picks.len() >= 2));
    Ok(out)
}
pub fn list(c: &Connection, u: i64, v: &Value) -> Result<Value> {
    let books = books(c, u, v)?;
    let data=books.iter().rev().map(|(key,book)|{
    let slides=book.slides();
    json!({"id":key,"name":book.title,"annual":key.ends_with("year"),"cover":slides[0],"slides":slides.len(),"photos":book.photos,"videos":book.videos,"favorites":book.favorites,"days":book.days.len(),"places":book.places.len()})
 }).collect::<Vec<_>>();
    Ok(json!({"stories":data}))
}
pub fn select(c: &Connection, u: i64, v: &Value) -> Result<()> {
    let books = books(c, u, v)?;
    let book = books
        .get(strval(v, "parent"))
        .ok_or(Client("回忆已更新，请刷新"))?;
    c.execute_batch("CREATE TEMP TABLE ranked(id TEXT PRIMARY KEY,position INTEGER)")?;
    for (i, id) in book.slides().iter().enumerate() {
        c.execute("INSERT INTO ranked VALUES(?,?)", params![id, i as i64])?;
    }
    Ok(())
}

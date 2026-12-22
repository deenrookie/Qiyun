use super::*;
use std::collections::{HashMap, HashSet};

struct Photo {
    id: String,
    name: String,
    hash: String,
    size: i64,
    star: bool,
    shared: bool,
    sig: u64,
    colors: Vec<u8>,
    aspect: f64,
    quality: f64,
}
impl Photo {
    fn similar(&self, p: &Self) -> bool {
        if self.hash == p.hash {
            return true;
        }
        if (self.aspect - p.aspect).abs() > 0.055 * self.aspect
            || (self.sig ^ p.sig).count_ones() > 6
        {
            return false;
        }
        self.colors
            .iter()
            .zip(&p.colors)
            .map(|(a, b)| a.abs_diff(*b) as u32)
            .sum::<u32>()
            <= 180
    }
    fn row(&self) -> Value {
        json!({"id":self.id,"name":self.name,"size":self.size,"quality":self.quality,"star":self.star,"shared":self.shared})
    }
}
fn groups(c: &Connection, u: i64) -> Result<Vec<Vec<Photo>>> {
    let mut q=c.prepare("SELECT f.id,f.name,f.hash,f.size,f.starred,(f.shared=1 OR EXISTS(SELECT 1 FROM members WHERE file=f.id)),m.signature,m.colors,m.aspect,m.quality
 FROM files f JOIN metrics m ON f.id=m.file WHERE f.uid=? AND f.ready=1 AND f.kind='image' AND f.trash=0
 ORDER BY f.starred DESC,m.quality DESC,f.size DESC,f.rowid")?;
    let mut rows = q.query([u])?;
    let mut sets: Vec<Vec<Photo>> = vec![];
    let mut buckets = HashMap::<(u8, u8), Vec<usize>>::new();
    // With at most six differing bits, two or more of the eight bytes must match.
    // Only compare each image with group representatives to avoid transitive matches.
    while let Some(row) = rows.next()? {
        let p = Photo {
            id: row.get(0)?,
            name: row.get(1)?,
            hash: row.get(2)?,
            size: row.get(3)?,
            star: row.get(4)?,
            shared: row.get(5)?,
            sig: u64::from_str_radix(&row.get::<_, String>(6)?, 16)?,
            colors: row.get(7)?,
            aspect: row.get(8)?,
            quality: row.get(9)?,
        };
        let keys: Vec<_> = p
            .sig
            .to_le_bytes()
            .into_iter()
            .enumerate()
            .map(|(i, v)| (i as u8, v))
            .collect();
        let mut seen = HashSet::new();
        let matched = keys
            .iter()
            .filter_map(|k| buckets.get(k))
            .flatten()
            .copied()
            .find(|i| seen.insert(*i) && sets[*i][0].similar(&p));
        if let Some(i) = matched {
            sets[i].push(p);
        } else {
            for k in keys {
                buckets.entry(k).or_default().push(sets.len());
            }
            sets.push(vec![p]);
        }
    }
    sets.retain(|s| s.len() > 1);
    sets.sort_by_key(|s| std::cmp::Reverse(s.len()));
    Ok(sets)
}
pub fn summary(c: &Connection, u: i64, v: &Value) -> Result<Value> {
    let id = strval(v, "id");
    let sets = groups(c, u)?;
    if !id.is_empty() {
        let set = sets
            .iter()
            .find(|s| s[0].id == id)
            .ok_or(Client("相似组已变化，请刷新"))?;
        return Ok(
            json!({"items":set.iter().take(201).map(Photo::row).collect::<Vec<_>>(),"total":set.len()}),
        );
    }
    let cats = studio::items(
        c,
        "SELECT m.category name,m.file cover,count(*) total,max(m.quality) score FROM metrics m JOIN files f ON f.id=m.file WHERE f.uid=? AND f.ready=1 AND f.trash=0 AND kind='image' GROUP BY m.category ORDER BY total DESC",
        [u],
    )?;
    let skip = v["skip"].as_u64().unwrap_or(0) as usize;
    let summaries:Vec<_>=sets.iter().skip(skip).take(40).map(|set|{
    let best=&set[0];
    let bytes:i64=set.iter().skip(1).filter(|p|!p.star&&!p.shared).map(|p|p.size).sum();
    json!({"id":best.id,"total":set.len(),"second":set[1].id,"exact":set.iter().all(|p|p.hash==best.hash),"bytes":bytes})
 }).collect();
    Ok(json!({"groups":summaries,"total":sets.len(),"categories":cats}))
}
pub fn guard(c: &Connection, u: i64, id: &str, ids: &[Value]) -> Result<()> {
    let sets = groups(c, u)?;
    let group = sets
        .iter()
        .find(|s| s[0].id == id)
        .ok_or(Client("相似组已变化，请刷新"))?;
    ensure!(
        ids.iter().all(|key| group
            .iter()
            .skip(1)
            .any(|p| !p.star && !p.shared && key.as_str() == Some(&p.id))),
        Client("保护推荐项、收藏和已共享或入册的照片，请重新核对")
    );
    Ok(())
}

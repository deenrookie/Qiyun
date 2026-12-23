//! Included by native.rs only when compiling the test harness. Child exits
//! without destructors, including with a live SQLite write transaction.
use super::*;
use std::process::{Command, exit};

pub(super) fn interrupt(point: &str) {
    if env::var("QY_TEST_EXIT_AT").as_deref() == Ok(point) {
        exit(86)
    }
}

fn exercise(root: &FsPath, stage: &str) -> Result<()> {
    let (app, _locks) = open(root)?;
    let mut c = app.db()?;
    c.execute_batch(include_str!("schema.sql"))?;
    let batches = app.root.join("batches");
    if stage == "recover" {
        recover(&app, &c)?;
        batch::recover(&app)?;
        // Restart recovery is safe to run a second time as well.
        recover(&app, &c)?;
        batch::recover(&app)?;
        assert!(fs::read_dir(&batches)?.next().is_none());
        assert!(fs::read_dir(app.root.join("journal"))?.next().is_none());
        assert!(!c.has("SELECT 1 FROM fs_commits", [])?);
        library::verify(&app, &c)?;
        return Ok(());
    }
    fs::create_dir_all(&batches)?;
    fs::create_dir(root.join("fixture"))?;
    c.execute(
        "INSERT INTO users(id,name,password,admin) VALUES(1,'fixture','disabled',0)",
        [],
    )?;
    let tx = c.transaction()?;
    let mut moves = Moves::default();
    for n in 0..3 {
        use std::io::Write;
        let bytes = format!("original-{n}");
        let id = crate::random();
        let src = PathBuf::from(".qiyun/batches").join(&id);
        let mut file = fs::File::create_new(root.join(&src))?;
        file.write_all(bytes.as_bytes())?;
        file.sync_all()?;
        drop(file);
        tx.execute("INSERT INTO files(id,uid,parent,name,kind,size,created,ready,hash) VALUES(?,1,'',?,'doc',?,0,1,?)",
            params![id,format!("{n}.txt"),bytes.len(),digest(&bytes)])?;
        moves.plan(&app, &tx, &id, src)?;
    }
    moves.commit_batch(&app, tx)?;
    panic!("test did not reach interruption point");
}

#[test]
fn crash_recovery() -> Result<()> {
    if let Ok(stage) = env::var("QY_TEST_EXIT_AT") {
        return exercise(&env::current_dir()?, &stage);
    }
    for point in [
        "intent",
        "first-rename",
        "directories",
        "committed",
        "retired",
    ] {
        let root = env::temp_dir().join(crate::random());
        fs::create_dir(&root)?;
        let child = |phase: &str| -> Result<_> {
            Ok(Command::new(env::current_exe()?)
                .current_dir(&root)
                .args([
                    "--exact",
                    "native::crash_tests::crash_recovery",
                    "--nocapture",
                ])
                .env("QIYUN_POOLS", "{}")
                .env("QY_TEST_EXIT_AT", phase)
                .output()?)
        };
        let cut = child(point)?;
        assert_eq!(
            cut.status.code(),
            Some(86),
            "{point} {}",
            String::from_utf8_lossy(&cut.stderr)
        );
        let recovery = child("recover")?;
        assert!(
            recovery.status.success(),
            "{point} {}",
            String::from_utf8_lossy(&recovery.stderr)
        );
        let committed = matches!(point, "committed" | "retired");
        let dir = root.join("fixture");
        assert_eq!(fs::read_dir(&dir)?.count(), if committed { 3 } else { 0 });
        if committed {
            for n in 0..3 {
                assert_eq!(
                    fs::read_to_string(dir.join(format!("{n}.txt")))?,
                    format!("original-{n}")
                );
            }
        }
        fs::remove_dir_all(root)?;
    }
    Ok(())
}

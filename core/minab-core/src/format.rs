use crate::engine::WordDto;
use crate::storage::{AppSettings, CustomWordRule};
use std::time::Duration;

pub fn format_text(words: &[WordDto]) -> String {
    let mut out = String::new();
    for w in words {
        if w.text.is_empty() {
            continue;
        }
        if w.text == "\n" || w.text == "\n\n" {
            out.push_str(&w.text);
            continue;
        }
        if !w.join && !out.is_empty() && !out.ends_with('\n') {
            out.push(' ');
        }
        out.push_str(&w.text);
    }
    out.trim().to_string()
}

/// Lightweight Persian typography normalizer (Arabic forms -> Persian, common ZWNJ half-spaces).
pub fn normalize_persian(input: &str) -> String {
    if input.is_empty() {
        return String::new();
    }
    let unified: String = input
        .chars()
        .map(|c| match c {
            'ي' | 'ى' => 'ی',
            'ك' => 'ک',
            'ة' => 'ه',
            '٠' => '۰',
            '١' => '۱',
            '٢' => '۲',
            '٣' => '۳',
            '٤' => '۴',
            '٥' => '۵',
            '٦' => '۶',
            '٧' => '۷',
            '٨' => '۸',
            '٩' => '۹',
            _ => c,
        })
        .collect();

    let tokens: Vec<&str> = unified.split(' ').collect();
    let mut out: Vec<String> = Vec::with_capacity(tokens.len());
    const ZWNJ: char = '\u{200C}';

    for tok in tokens {
        if let Some(prev) = out.last_mut() {
            if (*prev == "می" || *prev == "نمی") && !tok.is_empty() {
                prev.push(ZWNJ);
                prev.push_str(tok);
                continue;
            }
            if matches!(tok, "ها" | "های" | "هایی" | "هایم" | "هایت" | "هایش" | "تر" | "تری" | "ترین")
                && prev.chars().last().is_some_and(is_persian_letter)
            {
                prev.push(ZWNJ);
                prev.push_str(tok);
                continue;
            }
        }
        out.push(tok.to_string());
    }

    out.join(" ")
}

fn is_persian_letter(c: char) -> bool {
    ('\u{0621}'..='\u{06CC}').contains(&c) || c == 'گ' || c == 'چ' || c == 'پ' || c == 'ژ'
}

fn fmt_srt_time(seconds: f32) -> String {
    let ms_total = (seconds.max(0.0) * 1000.0).round() as u64;
    let h = ms_total / 3_600_000;
    let m = (ms_total % 3_600_000) / 60_000;
    let s = (ms_total % 60_000) / 1000;
    let ms = ms_total % 1000;
    format!("{h:02}:{m:02}:{s:02},{ms:03}")
}

fn fmt_vtt_time(seconds: f32) -> String {
    let ms_total = (seconds.max(0.0) * 1000.0).round() as u64;
    let h = ms_total / 3_600_000;
    let m = (ms_total % 3_600_000) / 60_000;
    let s = (ms_total % 60_000) / 1000;
    let ms = ms_total % 1000;
    format!("{h:02}:{m:02}:{s:02}.{ms:03}")
}

fn build_cues(words: &[WordDto]) -> Vec<(f32, f32, String)> {
    let mut cues: Vec<(f32, f32, String)> = Vec::new();
    let mut cue_words: Vec<&WordDto> = Vec::new();
    let mut char_len = 0usize;

    let flush = |cue_words: &mut Vec<&WordDto>, cues: &mut Vec<(f32, f32, String)>| {
        if cue_words.is_empty() {
            return;
        }
        let start = cue_words.first().map(|w| w.start).unwrap_or(0.0);
        let end = cue_words.last().map(|w| w.end).unwrap_or(start + 0.5).max(start + 0.2);
        let owned: Vec<WordDto> = cue_words.iter().map(|w| (*w).clone()).collect();
        let text = format_text(&owned);
        if !text.is_empty() {
            cues.push((start, end, text));
        }
        cue_words.clear();
    };

    for w in words {
        if w.text == "\n" || w.text == "\n\n" {
            flush(&mut cue_words, &mut cues);
            char_len = 0;
            continue;
        }
        let gap = cue_words
            .last()
            .map(|prev| w.start - prev.end)
            .unwrap_or(0.0);
        if !cue_words.is_empty() && (gap > 1.2 || char_len >= 54 || cue_words.len() >= 10) {
            flush(&mut cue_words, &mut cues);
            char_len = 0;
        }
        char_len += w.text.chars().count() + 1;
        cue_words.push(w);
        if w.text.ends_with('.') || w.text.ends_with('؟') || w.text.ends_with('?') || w.text.ends_with('!') {
            flush(&mut cue_words, &mut cues);
            char_len = 0;
        }
    }
    flush(&mut cue_words, &mut cues);
    cues
}

pub fn format_srt(words: &[WordDto]) -> String {
    let cues = build_cues(words);
    let mut out = String::new();
    for (idx, (start, end, text)) in cues.into_iter().enumerate() {
        out.push_str(&format!(
            "{}\n{} --> {}\n{}\n\n",
            idx + 1,
            fmt_srt_time(start),
            fmt_srt_time(end),
            text
        ));
    }
    out
}

pub fn remove_filler_words(input: &str) -> String {
    if input.trim().is_empty() {
        return input.to_string();
    }
    let lines: Vec<String> = input
        .split('\n')
        .map(|line| {
            let kept: Vec<&str> = line
                .split_whitespace()
                .filter(|tok| {
                    let core = tok
                        .trim_matches(|c: char| ",.?!؟،;:()[]\"'".contains(c))
                        .to_lowercase();
                    !matches!(
                        core.as_str(),
                        "um" | "uh" | "umm" | "uhh" | "erm" | "er" | "اممم" | "امم" | "آآآ"
                            | "آآ" | "اِممم" | "چیزه"
                    )
                })
                .collect();
            kept.join(" ")
        })
        .collect();
    lines.join("\n")
}

pub fn apply_custom_words(input: &str, rules: &[CustomWordRule]) -> String {
    if input.is_empty() || rules.is_empty() {
        return input.to_string();
    }
    let mut out = input.to_string();
    for rule in rules {
        let from = rule.from.trim();
        if from.is_empty() {
            continue;
        }
        out = out.replace(from, &rule.to);
    }
    out
}

pub fn post_process_text(input: &str, settings: &AppSettings) -> String {
    let mut text = if settings.persian_normalizer {
        normalize_persian(input)
    } else {
        input.to_string()
    };
    if settings.filler_word_removal {
        text = remove_filler_words(&text);
    }
    if !settings.custom_words.is_empty() {
        text = apply_custom_words(&text, &settings.custom_words);
    }
    text
}

pub fn run_llm_post_process(settings: &AppSettings, text: &str) -> Result<String, String> {
    if !settings.llm_enabled || text.trim().is_empty() {
        return Ok(text.to_string());
    }
    let url = settings.llm_url.trim();
    if url.is_empty() {
        return Err("LLM endpoint URL is empty".to_string());
    }

    let body = serde_json::json!({
        "model": settings.llm_model.trim(),
        "messages": [
            { "role": "system", "content": settings.llm_prompt },
            { "role": "user", "content": text }
        ],
        "temperature": 0.2,
        "stream": false
    });
    let payload = serde_json::to_string(&body).map_err(|e| e.to_string())?;

    let mut req = ureq::post(url)
        .timeout(Duration::from_secs(20))
        .set("Content-Type", "application/json");
    if !settings.llm_api_key.trim().is_empty() {
        req = req.set(
            "Authorization",
            &format!("Bearer {}", settings.llm_api_key.trim()),
        );
    }

    let resp = req
        .send_string(&payload)
        .map_err(|e| format!("LLM request failed: {e}"))?;
    let val: serde_json::Value = serde_json::from_reader(resp.into_reader())
        .map_err(|e| format!("Invalid LLM response JSON: {e}"))?;

    let content = val
        .get("choices")
        .and_then(|c| c.get(0))
        .and_then(|c0| c0.get("message"))
        .and_then(|m| m.get("content"))
        .and_then(|s| s.as_str())
        .or_else(|| {
            val.get("message")
                .and_then(|m| m.get("content"))
                .and_then(|s| s.as_str())
        })
        .or_else(|| val.get("response").and_then(|s| s.as_str()))
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| "LLM returned empty content".to_string())?;

    Ok(content.to_string())
}

pub fn format_vtt(words: &[WordDto]) -> String {
    let cues = build_cues(words);
    let mut out = String::from("WEBVTT\n\n");
    for (start, end, text) in cues {
        out.push_str(&format!(
            "{} --> {}\n{}\n\n",
            fmt_vtt_time(start),
            fmt_vtt_time(end),
            text
        ));
    }
    out
}

pub fn remove_filler_words(input: &str) -> String {
    if input.trim().is_empty() {
        return input.to_string();
    }
    let lines: Vec<String> = input
        .split('\n')
        .map(|line| {
            let kept: Vec<&str> = line
                .split_whitespace()
                .filter(|tok| {
                    let core = tok
                        .trim_matches(|c: char| ",.?!؟،;:()[]\"'".contains(c))
                        .to_lowercase();
                    !matches!(
                        core.as_str(),
                        "um" | "uh" | "umm" | "uhh" | "erm" | "er" | "اممم" | "امم" | "آآآ"
                            | "آآ" | "اِممم" | "چیزه"
                    )
                })
                .collect();
            kept.join(" ")
        })
        .collect();
    lines.join("\n")
}

pub fn apply_custom_words(input: &str, rules: &[CustomWordRule]) -> String {
    if input.is_empty() || rules.is_empty() {
        return input.to_string();
    }
    let mut out = input.to_string();
    for rule in rules {
        let from = rule.from.trim();
        if from.is_empty() {
            continue;
        }
        out = out.replace(from, &rule.to);
    }
    out
}

pub fn post_process_text(input: &str, settings: &AppSettings) -> String {
    let mut text = if settings.persian_normalizer {
        normalize_persian(input)
    } else {
        input.to_string()
    };
    if settings.filler_word_removal {
        text = remove_filler_words(&text);
    }
    if !settings.custom_words.is_empty() {
        text = apply_custom_words(&text, &settings.custom_words);
    }
    text
}

pub fn run_llm_post_process(settings: &AppSettings, text: &str) -> Result<String, String> {
    if !settings.llm_enabled || text.trim().is_empty() {
        return Ok(text.to_string());
    }
    let url = settings.llm_url.trim();
    if url.is_empty() {
        return Err("LLM endpoint URL is empty".to_string());
    }

    let body = serde_json::json!({
        "model": settings.llm_model.trim(),
        "messages": [
            { "role": "system", "content": settings.llm_prompt },
            { "role": "user", "content": text }
        ],
        "temperature": 0.2,
        "stream": false
    });
    let payload = serde_json::to_string(&body).map_err(|e| e.to_string())?;

    let mut req = ureq::post(url)
        .timeout(Duration::from_secs(20))
        .set("Content-Type", "application/json");
    if !settings.llm_api_key.trim().is_empty() {
        req = req.set(
            "Authorization",
            &format!("Bearer {}", settings.llm_api_key.trim()),
        );
    }

    let resp = req
        .send_string(&payload)
        .map_err(|e| format!("LLM request failed: {e}"))?;
    let val: serde_json::Value = serde_json::from_reader(resp.into_reader())
        .map_err(|e| format!("Invalid LLM response JSON: {e}"))?;

    let content = val
        .get("choices")
        .and_then(|c| c.get(0))
        .and_then(|c0| c0.get("message"))
        .and_then(|m| m.get("content"))
        .and_then(|s| s.as_str())
        .or_else(|| {
            val.get("message")
                .and_then(|m| m.get("content"))
                .and_then(|s| s.as_str())
        })
        .or_else(|| val.get("response").and_then(|s| s.as_str()))
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| "LLM returned empty content".to_string())?;

    Ok(content.to_string())
}

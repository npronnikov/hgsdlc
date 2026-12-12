// Windows accepts an RGBA overlay for the taskbar button. Render at twice the
// usual 16px icon size so Explorer can scale it for the user's display.
use tauri::image::Image;

const SIZE: usize = 32;
const GLYPHS: [[u8; 5]; 11] = [
    [7, 5, 5, 5, 7],
    [2, 6, 2, 2, 7],
    [7, 1, 7, 4, 7],
    [7, 1, 7, 1, 7],
    [5, 5, 7, 1, 1],
    [7, 4, 7, 1, 7],
    [7, 4, 7, 5, 7],
    [7, 1, 1, 1, 1],
    [7, 5, 7, 5, 7],
    [7, 5, 7, 1, 7],
    [0, 2, 7, 2, 0],
];

pub fn overlay(count: u32) -> Option<Image<'static>> {
    if count == 0 {
        return None;
    }
    let label = if count > 99 {
        String::from("99+")
    } else {
        count.to_string()
    };
    let mut rgba = vec![0; SIZE * SIZE * 4];
    for y in 0..SIZE {
        for x in 0..SIZE {
            let dx = x as f32 - 15.5;
            let dy = y as f32 - 15.5;
            let coverage = (16.0 - dx.hypot(dy)).clamp(0.0, 1.0);
            let pos = (y * SIZE + x) * 4;
            rgba[pos..pos + 4].copy_from_slice(&[209, 33, 54, (coverage * 255.0) as u8]);
        }
    }
    let scale = if label.len() == 3 { 2 } else { 3 };
    let left = (SIZE - (label.len() * 4 - 1) * scale) / 2;
    let top = (SIZE - 5 * scale) / 2;
    for (i, ch) in label.bytes().enumerate() {
        let digit = if ch == b'+' { 10 } else { (ch - b'0') as usize };
        for (row, bits) in GLYPHS[digit].iter().enumerate() {
            for col in 0..3 {
                if bits & (4 >> col) == 0 {
                    continue;
                }
                let x = left + (i * 4 + col) * scale;
                for y in top + row * scale..top + (row + 1) * scale {
                    let pos = (y * SIZE + x) * 4;
                    rgba[pos..pos + scale * 4].fill(255);
                }
            }
        }
    }
    Some(Image::new_owned(rgba, SIZE as u32, SIZE as u32))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn clears_zero_and_renders_distinct_counts_up_to_the_limit() {
        assert!(overlay(0).is_none());
        assert_ne!(overlay(1).unwrap().rgba(), overlay(9).unwrap().rgba());
        assert_ne!(overlay(99).unwrap().rgba(), overlay(100).unwrap().rgba());
        assert_eq!(
            overlay(100).unwrap().rgba(),
            overlay(u32::MAX).unwrap().rgba()
        );
    }
}

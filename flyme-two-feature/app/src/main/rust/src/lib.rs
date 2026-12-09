use jni::objects::JClass;
use jni::sys::{jfloat, jfloatArray, jint};
use jni::JNIEnv;

const LEFT_EFFECT_START: f32 = 1.25;
const LEFT_CULL_DISTANCE: f32 = 3.0;

fn curve(distance: f32) -> f32 {
    if distance.is_finite() {
        distance.abs().ln_1p() / 2.0_f32.ln()
    } else {
        0.0
    }
}

fn project(distance: f32, size: f32, anchor: f32, inset: f32) -> [f32; 5] {
    let amount = curve(distance);
    let offset = if distance < 0.0 {
        -(anchor + inset) * amount / (amount + 3.0)
    } else {
        size * 0.425 * distance * (1.0 + amount)
    };
    let fade = if distance < -LEFT_EFFECT_START {
        curve(distance + LEFT_EFFECT_START)
    } else {
        0.0
    };
    let opacity = if distance < -LEFT_EFFECT_START {
        (1.0 - 0.28 * fade).max(0.25)
    } else {
        1.0
    };
    let visibility_progress = ((distance + LEFT_CULL_DISTANCE)
        / (LEFT_CULL_DISTANCE - LEFT_EFFECT_START))
        .clamp(0.0, 1.0);
    let visibility = visibility_progress * visibility_progress
        * (3.0 - 2.0 * visibility_progress);
    let title_progress = (distance + 1.5).clamp(0.0, 1.0);
    let title = title_progress * title_progress * (3.0 - 2.0 * title_progress);
    let blur = if distance < -LEFT_EFFECT_START {
        (3.0 * fade).min(6.0)
    } else {
        0.0
    };
    [1.0, offset, opacity * visibility, title, blur]
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rikumi_flymemod_StackedRecentsGeometry_nativeProject(
    env: JNIEnv,
    _class: JClass,
    distance: jfloat,
    size: jfloat,
    anchor: jfloat,
    inset: jfloat,
) -> jfloatArray {
    let result = project(distance, size, anchor, inset);
    let array = env
        .new_float_array(result.len() as jint)
        .expect("float array");
    env.set_float_array_region(&array, 0, &result)
        .expect("float values");
    array.into_raw()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_dev_rikumi_flymemod_StackedRecentsGeometry_nativeVersion(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    1
}

#[cfg(test)]
mod tests {
    use super::project;

    #[test]
    fn cards_keep_equal_scale_and_finite_geometry() {
        for step in -48..=48 {
            let result = project(step as f32 * 0.25, 240.0, 500.0, 24.0);
            assert_eq!(result[0], 1.0);
            assert!(result.iter().all(|value| value.is_finite()));
        }
    }
}

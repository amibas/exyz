mod adapter;
mod blep;
mod dispatch;
mod e621;
mod legacy;
mod limiter;
mod runtime;
mod wire;

#[cfg(test)]
mod bridge_tests;

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr::null_mut;

use jni::objects::{JObject, JString};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;

use crate::runtime::{BRIDGE, RUNTIME};
use crate::wire::{ErrorCode, WireEnvelope};

#[cfg(target_os = "android")]
const USER_AGENT: &str = env!("EXYZ_ANDROID_USER_AGENT");
#[cfg(not(target_os = "android"))]
const USER_AGENT: &str = concat!(
    "Exyz/",
    env!("CARGO_PKG_VERSION"),
    " (native Android client)"
);

#[no_mangle]
pub extern "system" fn Java_net_exyz_app_Native_execute(
    mut env: JNIEnv,
    _this: JObject,
    request_id: jlong,
    site: JString,
    op_json: JString,
    username: JString,
    key: JString,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let mut read = |value: &JString| env.get_string(value).map(String::from).map_err(|_| ());
        let site = read(&site)?;
        let op = read(&op_json)?;
        let user = read(&username)?;
        let key = read(&key)?;
        let envelope = match &*BRIDGE {
            Ok(bridge) => RUNTIME.block_on(bridge.request(request_id, &site, &op, (&user, &key))),
            Err(error) => WireEnvelope::Err(*error),
        };
        let json = serde_json::to_string(&envelope).map_err(|_| ())?;
        env.new_string(json).map(JString::into_raw).map_err(|_| ())
    }));
    match result {
        Ok(Ok(json)) => json,
        _ => {
            throw(
                &mut env,
                "java/lang/IllegalStateException",
                "native request failed",
            );
            null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_net_exyz_app_Native_cancel(
    mut env: JNIEnv,
    _this: JObject,
    request_id: jlong,
) {
    if catch_unwind(|| {
        if let Ok(bridge) = &*BRIDGE {
            bridge.cancel(request_id);
        }
    })
    .is_err()
    {
        throw(
            &mut env,
            "java/lang/IllegalStateException",
            "native cancellation failed",
        );
    }
}

#[no_mangle]
pub extern "system" fn Java_net_exyz_app_Native_request(
    mut env: JNIEnv,
    _this: JObject,
    site: JString,
    action: JString,
    arg: JString,
    page: jint,
    username: JString,
    key: JString,
    limit: jint,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let mut read = |value: &JString| {
            env.get_string(value)
                .map(String::from)
                .map_err(|_| ErrorCode::BadRequest)
        };
        let site = read(&site)?;
        let action = read(&action)?;
        let arg = read(&arg)?;
        let user = read(&username)?;
        let key = read(&key)?;
        let bridge = BRIDGE.as_ref().map_err(|error| error.code)?;
        let json = RUNTIME.block_on(legacy::request(
            bridge,
            &site,
            &action,
            &arg,
            page,
            (&user, &key),
            limit,
        ))?;
        env.new_string(json)
            .map(JString::into_raw)
            .map_err(|_| ErrorCode::Decode)
    }))
    .unwrap_or(Err(ErrorCode::Decode));
    result.unwrap_or_else(|code| {
        throw(&mut env, "java/io/IOException", code.as_str());
        null_mut()
    })
}

fn throw(env: &mut JNIEnv, class: &str, message: &str) {
    if !env.exception_check().unwrap_or(true) {
        let _ = env.throw_new(class, message);
    }
}

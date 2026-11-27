// The embedded Python: started once per process, then called with one string, answering one.
#include <Python.h>
#include <android/log.h>
#include <jni.h>

#define TAG "bolt"
static PyObject *mod;  // the module started: boltdl (downloads) or update (settings)

static jstring str(JNIEnv *env, PyObject *o) {  // a Python str (ASCII by contract) to Java
    const char *s = o ? PyUnicode_AsUTF8(o) : NULL;
    return s ? (*env)->NewStringUTF(env, s) : NULL;
}

static jstring error(JNIEnv *env, const char *what) {
    if (PyErr_Occurred()) PyErr_Print();  // to logcat, through Python's stderr
    __android_log_print(ANDROID_LOG_ERROR, TAG, "python: %s", what);
    char buf[256];
    snprintf(buf, sizeof buf, "{\"error\": \"python: %s\"}", what);
    return (*env)->NewStringUTF(env, buf);
}

// paths: the module search path, in order. Imports module, returns module.init(files)'s JSON.
JNIEXPORT jstring JNICALL Java_dev_boltdl_Py_init(JNIEnv *env, jclass c, jstring home, jobjectArray paths, jstring module, jstring files) {
    PyConfig config;
    PyConfig_InitIsolatedConfig(&config);
    config.site_import = 0;           // no site-packages to look through
    config.write_bytecode = 0;        // everything ships compiled
    config.install_signal_handlers = 0;  // the app's signals are Android's
    const char *h = (*env)->GetStringUTFChars(env, home, NULL);
    PyStatus st = PyConfig_SetBytesString(&config, &config.home, h);
    (*env)->ReleaseStringUTFChars(env, home, h);
    config.module_search_paths_set = 1;
    for (jsize i = 0, n = (*env)->GetArrayLength(env, paths); i < n && !PyStatus_Exception(st); i++) {
        jstring p = (*env)->GetObjectArrayElement(env, paths, i);
        const char *s = (*env)->GetStringUTFChars(env, p, NULL);
        wchar_t *w = Py_DecodeLocale(s, NULL);
        st = PyWideStringList_Append(&config.module_search_paths, w);
        PyMem_RawFree(w);
        (*env)->ReleaseStringUTFChars(env, p, s);
    }
    if (!PyStatus_Exception(st)) st = Py_InitializeFromConfig(&config);
    PyConfig_Clear(&config);
    if (PyStatus_Exception(st)) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "python init: %s", st.err_msg ? st.err_msg : "?");
        return (*env)->NewStringUTF(env, "{\"error\": \"python didn't start\"}");
    }
    jstring out;
    const char *name = (*env)->GetStringUTFChars(env, module, NULL);
    mod = PyImport_ImportModule(name);
    (*env)->ReleaseStringUTFChars(env, module, name);
    if (!mod) {
        out = error(env, "import");
    } else {
        const char *f = (*env)->GetStringUTFChars(env, files, NULL);
        PyObject *r = PyObject_CallMethod(mod, "init", "s", f);
        (*env)->ReleaseStringUTFChars(env, files, f);
        out = r ? str(env, r) : error(env, "init");
        Py_XDECREF(r);
    }
    PyEval_SaveThread();  // let go of the GIL: yt-dlp may start threads of its own
    return out;
}

JNIEXPORT jstring JNICALL Java_dev_boltdl_Py_call(JNIEnv *env, jclass c, jstring fn, jstring arg) {
    if (!mod) return (*env)->NewStringUTF(env, "{\"error\": \"python isn't running\"}");
    PyGILState_STATE g = PyGILState_Ensure();
    const char *f = (*env)->GetStringUTFChars(env, fn, NULL);
    const char *a = (*env)->GetStringUTFChars(env, arg, NULL);
    PyObject *r = PyObject_CallMethod(mod, f, "s", a);
    jstring out = r ? str(env, r) : error(env, f);
    Py_XDECREF(r);
    (*env)->ReleaseStringUTFChars(env, fn, f);
    (*env)->ReleaseStringUTFChars(env, arg, a);
    PyGILState_Release(g);
    return out;
}

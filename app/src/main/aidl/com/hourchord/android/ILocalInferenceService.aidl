package com.hourchord.android;

import android.os.Bundle;

interface ILocalInferenceService {
    Bundle healthCheck();
    Bundle infer(in Bundle request);
    oneway void cancelRequest(String token);
    oneway void cancelAll();
    Bundle unloadModel();
    Bundle recycleIdleProcess();
}

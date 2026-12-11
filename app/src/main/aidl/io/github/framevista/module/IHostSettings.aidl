package io.github.framevista.module;

import android.os.Bundle;

interface IHostSettings {
    Bundle snapshot();
    Bundle update(in Bundle changes);
}

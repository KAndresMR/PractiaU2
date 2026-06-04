#include <jni.h>
#include <string>
#include <opencv2/opencv.hpp>
#include <android/bitmap.h>
#include <android/log.h>

#define LOG_TAG "PractiaU2_Native"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// =============================================================================
// FUNCIONES MODULARES - PARTE 1-A
// =============================================================================

/**
 * PARTE 1-A: In-camera transformation effect
 * Implementa la fórmula: Imagen Salida(x,y) = (1-α)·B(x,y) + α·R(x,y)
 * Requisito: Uso de cv::split para separación de canales.
 */
void applyInCameraTransformation(cv::Mat& mat, float alpha) {
    std::vector<cv::Mat> channels;
    cv::split(mat, channels);

    if (channels.size() >= 3) {
        cv::Mat r_chan = channels[0];
        cv::Mat b_chan = channels[2];
        cv::Mat a_chan = (channels.size() > 3) ? channels[3] : cv::Mat();

        cv::Mat combined;
        cv::addWeighted(b_chan, 1.0f - alpha, r_chan, alpha, 0.0, combined);

        std::vector<cv::Mat> out_channels;
        if (!a_chan.empty()) {
            out_channels = {combined, combined, combined, a_chan};
        } else {
            out_channels = {combined, combined, combined};
        }
        cv::merge(out_channels, mat);
    }
}

// =============================================================================
// FUNCIONES MODULARES - PARTE 1-B
// =============================================================================

/**
 * 1-B: Generación de Máscara Chroma Key
 * Convierte a espacio HSV y genera máscara binaria (cv::inRange).
 */
cv::Mat generateChromaMask(const cv::Mat& src, int chromaColor, int threshold) {
    cv::Mat hsv, rgb, mask;
    cv::cvtColor(src, rgb, cv::COLOR_RGBA2RGB);
    cv::cvtColor(rgb, hsv, cv::COLOR_RGB2HSV);

    // 0 = Verde (Hue ~60), 1 = Azul (Hue ~120)
    int targetHue = (chromaColor == 0) ? 60 : 120;

    // Definir rangos (S y V con márgenes para sombras)
    cv::Scalar lower(std::max(0, targetHue - threshold), 40, 40);
    cv::Scalar upper(std::min(179, targetHue + threshold), 255, 255);

    cv::inRange(hsv, lower, upper, mask);

    // Limpieza morfológica para mejorar la calidad de la máscara
    cv::Mat kernel = cv::getStructuringElement(cv::MORPH_RECT, cv::Size(3, 3));
    cv::morphologyEx(mask, mask, cv::MORPH_OPEN, kernel);
    cv::morphologyEx(mask, mask, cv::MORPH_CLOSE, kernel);

    return mask;
}

/**
 * 1-B: Inyección de Ruido Sintético sobre el primer plano
 * Aplica ruido Gaussiano y Speckle sobre el área de fgMask.
 */
void applyNoiseToForeground(cv::Mat& mat, const cv::Mat& fgMask, float gStd, float sStd) {
    if (gStd <= 0.0f && sStd <= 0.0f) return;

    cv::Mat floatMat;
    mat.convertTo(floatMat, CV_32FC4);

    // 1. Ruido Gaussiano (Aditivo)
    if (gStd > 0.0f) {
        cv::Mat noise(mat.size(), CV_32FC4);
        cv::randn(noise, cv::Scalar(0,0,0,0), cv::Scalar(gStd, gStd, gStd, 0));
        cv::add(floatMat, noise, floatMat);
    }

    // 2. Ruido Speckle (Multiplicativo)
    if (sStd > 0.0f) {
        std::vector<cv::Mat> channels;
        cv::split(floatMat, channels);
        cv::Mat noise(mat.size(), CV_32FC1);
        cv::randn(noise, 0.0, sStd);
        for (int i = 0; i < 3; i++) {
            cv::Mat speckle;
            cv::multiply(channels[i], noise, speckle);
            channels[i] += speckle;
        }
        cv::merge(channels, floatMat);
    }

    cv::Mat result;
    floatMat.convertTo(result, CV_8UC4);
    result.copyTo(mat, fgMask);
}

/**
 * 1-B: Filtros Espaciales de Suavizado
 * Aplica Mediana o Desenfoque Gaussiano sobre fgMask.
 */
void applySpatialFiltering(cv::Mat& mat, const cv::Mat& fgMask, int type, int kSize) {
    if (kSize < 3) return;
    if (kSize % 2 == 0) kSize++; // El kernel debe ser impar

    cv::Mat filtered;
    if (type == 0) { // Mediana
        cv::medianBlur(mat, filtered, kSize);
    } else { // Gaussiano
        cv::GaussianBlur(mat, filtered, cv::Size(kSize, kSize), 0);
    }
    filtered.copyTo(mat, fgMask);
}

// =============================================================================
// INTERFAZ JNI
// =============================================================================

extern "C"
JNIEXPORT void JNICALL
Java_com_example_practiau2_MainActivity_processFrame(
        JNIEnv* env,
        jobject /* this */,
        jobject bitmap,
        jfloat alpha,
        jboolean isStrussEnabled,
        jboolean isChromaEnabled,
        jint chromaColor,
        jint chromaThreshold,
        jobject bgBitmap,
        jboolean isNoiseEnabled,
        jfloat gStd,
        jfloat sStd,
        jboolean isFilterEnabled,
        jint filterType,
        jint filterKernelSize) {

    AndroidBitmapInfo info;
    void* pixels = nullptr;

    if (AndroidBitmap_getInfo(env, bitmap, &info) < 0 || AndroidBitmap_lockPixels(env, bitmap, &pixels) < 0) {
        return;
    }

    cv::Mat mat(info.height, info.width, CV_8UC4, pixels);

    try {
        // Inicializar máscaras
        cv::Mat chromaMask = cv::Mat::zeros(mat.size(), CV_8UC1);
        cv::Mat fgMask = cv::Mat::ones(mat.size(), CV_8UC1) * 255;

        // Calcular máscara si Chroma, Ruido o Filtro están activos
        if (isChromaEnabled || isNoiseEnabled || isFilterEnabled) {
            chromaMask = generateChromaMask(mat, chromaColor, chromaThreshold);
            cv::bitwise_not(chromaMask, fgMask);
        }

        // Guardar canal Alpha original
        cv::Mat originalAlpha;
        std::vector<cv::Mat> matChannels;
        cv::split(mat, matChannels);
        if (matChannels.size() > 3) originalAlpha = matChannels[3].clone();

        // PASO 1: Efecto In-camera Transformation (Parte 1-A)
        if (isStrussEnabled) {
            applyInCameraTransformation(mat, alpha);
        }

        // PASO 2: Segmentación de Fondo (Parte 1-B)
        if (isChromaEnabled) {
            AndroidBitmapInfo bgInfo;
            void* bgPixels = nullptr;
            if (bgBitmap != nullptr && AndroidBitmap_getInfo(env, bgBitmap, &bgInfo) >= 0 &&
                AndroidBitmap_lockPixels(env, bgBitmap, &bgPixels) >= 0) {

                cv::Mat bgMat(bgInfo.height, bgInfo.width, CV_8UC4, bgPixels);
                cv::Mat bgResized;
                cv::resize(bgMat, bgResized, mat.size());
                bgResized.copyTo(mat, chromaMask);
                AndroidBitmap_unlockPixels(env, bgBitmap);
            } else {
                // Color de reemplazo por defecto (gris oscuro) si no hay imagen
                mat.setTo(cv::Scalar(18, 18, 18, 255), chromaMask);
            }
        }

        // PASO 3: Inyección de Ruido (Parte 1-B)
        if (isNoiseEnabled) {
            applyNoiseToForeground(mat, fgMask, gStd, sStd);
        }

        // PASO 4: Filtrado Espacial (Parte 1-B)
        if (isFilterEnabled) {
            applySpatialFiltering(mat, fgMask, filterType, filterKernelSize);
        }

        // Restaurar canal Alpha para evitar problemas de transparencia
        if (!originalAlpha.empty()) {
            cv::split(mat, matChannels);
            if (matChannels.size() > 3) {
                matChannels[3] = originalAlpha;
                cv::merge(matChannels, mat);
            }
        }

    } catch (const std::exception& e) {
        LOGE("!!! Excepción en proceso nativo: %s", e.what());
    }

    AndroidBitmap_unlockPixels(env, bitmap);
}
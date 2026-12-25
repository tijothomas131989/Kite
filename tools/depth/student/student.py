# The student: MobileNetV2 encoder (ImageNet weights) + a light decoder with skips. Input 192x256x3
# normalised; output 192x256 relative inverse depth.
import os
os.environ.setdefault('TF_CPP_MIN_LOG_LEVEL', '2')
import tensorflow as tf
L = tf.keras.layers

def sep(x, c, name):
    x = L.DepthwiseConv2D(3, padding='same', use_bias=False, name=name+'_dw')(x)
    x = L.BatchNormalization(name=name+'_dwbn')(x); x = L.ReLU(6., name=name+'_dwr')(x)
    x = L.Conv2D(c, 1, use_bias=False, name=name+'_pw')(x)
    x = L.BatchNormalization(name=name+'_pwbn')(x); return L.ReLU(6., name=name+'_pwr')(x)

def build(alpha=0.75, dec=(96, 64, 40, 24), weights='imagenet', H=192, W=256):
    base = tf.keras.applications.MobileNetV2(input_shape=(H, W, 3), alpha=alpha, include_top=False, weights=weights)
    skips = [base.get_layer(n).output for n in ('block_13_expand_relu', 'block_6_expand_relu', 'block_3_expand_relu', 'block_1_expand_relu')]
    x = base.get_layer('out_relu').output  # stride 32
    x = L.Conv2D(dec[0], 1, use_bias=False, name='top')(x); x = L.ReLU(6., name='top_r')(x)
    for i, (s, c) in enumerate(zip(skips, dec + (dec[-1],))):
        x = L.UpSampling2D(2, interpolation='bilinear', name=f'up{i}')(x)
        s = L.Conv2D(c, 1, use_bias=False, name=f'skip{i}')(s)
        x = L.Concatenate(name=f'cat{i}')([x, s])
        x = sep(x, c, f'dec{i}')
    x = L.Conv2D(1, 3, padding='same', name='head')(x)          # stride 2
    x = L.UpSampling2D(2, interpolation='bilinear', name='upout')(x)
    out = L.Reshape((H, W), name='depth')(x)
    return tf.keras.Model(base.input, out, name='kite_depth_student')

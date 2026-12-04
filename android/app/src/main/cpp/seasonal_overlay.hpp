// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 SpektraLens contributors. See NOTICE for upstream attribution.
#pragma once

#include "edit_pipeline.hpp"

#ifndef SPEKTRA_SEASONAL_PACK
#define SPEKTRA_SEASONAL_PACK 0
#endif

namespace mobile {

struct SeasonalOverlay {
    std::string overlay_id;
    bool thumb_mode = false;
    bool enabled = false;

#if SPEKTRA_SEASONAL_PACK
    explicit SeasonalOverlay(const spk::Json &edits);
    bool active() const { return enabled; }
    void apply(Image16 &image, uint32_t left, uint32_t top, uint32_t width, uint32_t height,
               const std::string &resources) const;
#else
    explicit SeasonalOverlay(const spk::Json &) {}
    bool active() const { return false; }
    void apply(Image16 &, uint32_t, uint32_t, uint32_t, uint32_t, const std::string &) const {}
#endif
};

} // namespace mobile

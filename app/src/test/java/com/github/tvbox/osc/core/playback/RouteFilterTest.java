package com.github.tvbox.osc.core.playback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.github.tvbox.osc.bean.VodInfo;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class RouteFilterTest {

    @Test
    public void dropsWebPlayerYunRoutesWhenDirectM3u8Exists() {
        List<VodInfo.VodSeriesFlag> flags = new ArrayList<>();
        flags.add(new VodInfo.VodSeriesFlag("hhyun"));
        flags.add(new VodInfo.VodSeriesFlag("hhm3u8"));
        flags.add(new VodInfo.VodSeriesFlag("bfzyyun"));

        Map<String, List<VodInfo.VodSeries>> map = new LinkedHashMap<>();
        map.put("hhyun", Collections.singletonList(new VodInfo.VodSeries("第1集", "https://play.hh.com/share/abc123")));
        map.put("hhm3u8", Collections.singletonList(new VodInfo.VodSeries("第1集", "https://cdn.hh.com/v1/index.m3u8")));
        map.put("bfzyyun", Collections.singletonList(new VodInfo.VodSeries("第1集", "https://play.bf.com/player/123.html")));

        RouteFilter.filterDirectRoutes(flags, map);

        assertEquals(1, flags.size());
        assertEquals("hhm3u8", flags.get(0).name);
        assertEquals(1, map.size());
        assertTrue(map.containsKey("hhm3u8"));
        assertFalse(map.containsKey("hhyun"));
    }

    @Test
    public void preservesFallbackWhenOnlyWebRoutesExist() {
        List<VodInfo.VodSeriesFlag> flags = new ArrayList<>();
        flags.add(new VodInfo.VodSeriesFlag("hhyun"));

        Map<String, List<VodInfo.VodSeries>> map = new LinkedHashMap<>();
        map.put("hhyun", Collections.singletonList(new VodInfo.VodSeries("第1集", "https://play.hh.com/share/abc123")));

        RouteFilter.filterDirectRoutes(flags, map);

        assertEquals(1, flags.size());
        assertEquals("hhyun", flags.get(0).name);
    }

    @Test
    public void recognizesDirectUrlEvenWhenFlagNameEndsInYun() {
        List<VodInfo.VodSeries> list = Collections.singletonList(
                new VodInfo.VodSeries("HD", "https://cdn.example.com/movie/index.m3u8?token=1"));
        assertTrue(RouteFilter.isDirectStreamRoute("customyun", list));
    }
}

import React from 'react';
import {
  Chart,
  Line,
  Axis,
  Area,
  Tooltip,
  Coordinate,
  Legend,
} from 'bizcharts';
import CustomTooltip from './customer-tooltip';
import { Spin } from '@arco-design/web-react';

interface AreaPolarProps {
  data: { item: string; [field: string]: string | number }[];
  loading: boolean;
  fields: string[];
  height: number;
}
function AreaPolar(props: AreaPolarProps) {
  const { data, loading, fields, height } = props;

  const rows = data.flatMap((row) =>
    fields.map((category) => ({
      item: row.item,
      category,
      score: row[category],
    }))
  );

  return (
    <Spin loading={loading} style={{ width: '100%' }}>
      <Chart
        height={height || 400}
        padding={0}
        data={rows}
        autoFit
        scale={{
          score: {
            min: 0,
            max: 80,
          },
        }}
        interactions={['legend-highlight']}
        className={'chart-wrapper'}
      >
        <Coordinate type="polar" radius={0.8} />
        <Tooltip shared>
          {(title, items) => {
            return <CustomTooltip title={title} data={items} />;
          }}
        </Tooltip>
        <Line
          position="item*score"
          size="2"
          color={['category', ['#313CA9', '#21CCFF', '#249EFF']]}
        />
        <Area
          position="item*score"
          tooltip={false}
          color={[
            'category',
            [
              'rgba(49, 60, 169, 0.4)',
              'rgba(33, 204, 255, 0.4)',
              'rgba(36, 158, 255, 0.4)',
            ],
          ]}
        />
        <Axis name="score" label={false} />
        <Legend
          position="right"
          marker={(_, index) => {
            return {
              symbol: 'circle',
              style: {
                r: 4,
                lineWidth: 0,
                fill: ['#313CA9', '#21CCFF', '#249EFF'][index],
              },
            };
          }}
          name="category"
        />
      </Chart>
    </Spin>
  );
}

export default AreaPolar;
